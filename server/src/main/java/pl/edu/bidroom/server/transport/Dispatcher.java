package pl.edu.bidroom.server.transport;

import com.fasterxml.jackson.databind.JsonNode;
import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.*;
import pl.edu.bidroom.server.*;
import pl.edu.bidroom.server.persistence.*;
import pl.edu.bidroom.server.service.*;
import java.time.*;
import java.util.*;
import static pl.edu.bidroom.common.BusinessException.require;

public final class Dispatcher {
    private final Database db;private final AuthService auth;private final AuctionService auctions;private final CommandService commands;private final LogService logs;private final ReportService reports;private final Clock clock;private final ServerConfig config;
    private final PhotoService photos;private final ChatService chat;private final Metrics metrics;private final java.util.function.Consumer<UUID> watcherNotifier;private final java.util.function.Supplier<Set<Long>> onlineUsers;
    @FunctionalInterface public interface Metrics {Object get() throws Exception;}
    private final RateLimiter limiter=new RateLimiter();
    public Dispatcher(Database db,AuthService auth,AuctionService auctions,CommandService commands,LogService logs,ReportService reports,PhotoService photos,ChatService chat,Clock clock,ServerConfig config,Metrics metrics,java.util.function.Consumer<UUID> watcherNotifier,java.util.function.Supplier<Set<Long>> onlineUsers) {
        this.db=db;this.auth=auth;this.auctions=auctions;this.commands=commands;this.logs=logs;this.reports=reports;this.clock=clock;this.config=config;this.photos=photos;this.chat=chat;this.metrics=metrics;this.watcherNotifier=watcherNotifier;this.onlineUsers=onlineUsers==null?Set::of:onlineUsers;
    }
    public Wire dispatch(ClientSessionHandler session,Wire request) throws Exception {
        UUID id=request.requestId();require(id!=null&&"REQUEST".equals(request.kind())&&request.operation()!=null,"BAD_REQUEST","Niepoprawna koperta.");
        require(request.protocolVersion()==2,"PROTOCOL_UNSUPPORTED","Nieobsługiwana wersja protokołu.");
        require(session.hello||"HELLO".equals(request.operation()),"BAD_REQUEST","Najpierw wyślij HELLO.");
        JsonNode p=request.payload();require(p!=null&&p.isObject(),"BAD_REQUEST","Nieprawidłowe dane polecenia.");String op=request.operation();
        require(!containsNulByte(p),"BAD_REQUEST","Niedozwolony znak sterujący w żądaniu.");
        if(op.equals("HELLO")) { session.hello=true;return ok(id,Map.of("serverVersion","1.4.0","maxClients",config.maxClients(),"maxLiveAuctions",config.maxAuctions(),"available",true,"winNotices",true,"chat",chat!=null,"directChat",chat!=null)); }
        if(op.equals("PING"))return ok(id,Map.of("available",true));
        if(op.equals("REGISTER")) {
            limiter.check(session.address());
            User registered=auth.register(Json.read(p,Registration.class));
            logs.record("INFO","REGISTER",registered.id(),null,"Nowe konto: "+registered.displayName()+" (@"+registered.login()+", #"+registered.id()+") z "+session.address());
            return ok(id,registered);
        }
        if(op.equals("LOGIN")) {
            limiter.check(session.address());
            Credentials creds=Json.read(p,Credentials.class);
            AuthService.Login login;
            try { login=auth.login(creds); }
            catch(BusinessException ex) {
                String handle=AuthService.sanitizeSingleLine(creds.login(),64);
                if(handle.isEmpty()) handle="?";
                logs.record("WARN","LOGIN_FAILED",null,null,"Nieudane logowanie @"+handle+" z "+session.address()+" ("+ex.code()+")");
                throw ex;
            }
            if(session.userId!=null) { reports.clear(session.userId);photos.clear(session.userId); }
            var oldSubs=List.copyOf(session.subscriptions);
            auth.logout(session.token);session.subscriptions.clear();session.token=login.token();
            User logged=login.user();
            session.userId=logged.id();session.admin=logged.admin();session.userLogin=logged.login();session.userDisplayName=logged.displayName();
            oldSubs.forEach(watcherNotifier);
            logs.record("INFO","LOGIN",logged.id(),null,"Zalogowano: "+logged.displayName()+" (@"+logged.login()+", "+(logged.admin()?"ADMIN":"USER")+") z "+session.address());
            return ok(id,login);
        }
        if(op.equals("SESSION_RESUME")) {
            limiter.check(session.address());
            String token=string(p,"token",256);
            User user;
            try { user=auth.authenticate(token); }
            catch(BusinessException ex) {
                logs.record("WARN","SESSION_RESUME_FAILED",null,null,"Nieudane wznowienie sesji z "+session.address()+" ("+ex.code()+")");
                throw ex;
            }
            if(session.userId!=null&&!session.userId.equals(user.id())) {
                reports.clear(session.userId);photos.clear(session.userId);
            }
            var oldSubs=List.copyOf(session.subscriptions);
            session.token=token;session.userId=user.id();session.admin=user.admin();session.userLogin=user.login();session.userDisplayName=user.displayName();
            session.subscriptions.clear();
            oldSubs.forEach(watcherNotifier);
            logs.record("INFO","SESSION_RESUME",user.id(),null,"Wznowiono sesję: "+user.displayName()+" (@"+user.login()+") z "+session.address());
            return ok(id,Map.of("user",user));
        }
        User user=auth.authenticate(session.token);session.userId=user.id();session.admin=user.admin();session.userLogin=user.login();session.userDisplayName=user.displayName();
        if(op.startsWith("ADMIN_"))require(user.admin(),"FORBIDDEN","Wymagane uprawnienia administratora.");
        switch(op) {
            case "LOGOUT" -> {
                var oldSubs=List.copyOf(session.subscriptions);
                auth.logout(session.token);reports.clear(user.id());photos.clear(user.id());
                session.token=null;session.userId=null;session.admin=false;session.userLogin=null;session.userDisplayName=null;
                session.subscriptions.clear();oldSubs.forEach(watcherNotifier);
                logs.record("INFO","LOGOUT",user.id(),null,"Wylogowano: "+user.displayName()+" (@"+user.login()+") z "+session.address());
                return ok(id,Map.of());
            }
            case "CREATE_DRAFT","UPDATE_DRAFT" -> { return auctions.mutate(user,id,op,Json.read(p,Draft.class)); }
            case "PUBLISH_AUCTION" -> {
                Publish pub=Json.read(p,Publish.class);
                Wire res=auctions.mutate(user,id,op,pub);
                if(Boolean.TRUE.equals(res.ok())) {
                    long num=res.payload().path("auctionNumber").asLong();
                    String title=res.payload().path("title").asText("");
                    logs.record("INFO","AUCTION_PUBLISHED",user.id(),pub.auctionId(),user.displayName()+" (@"+user.login()+") opublikował(a) aukcję #"+num+" („"+title+"”)");
                }
                return res;
            }
            case "PLACE_BID" -> {
                PlaceBid bid=Json.read(p,PlaceBid.class);
                Wire res=auctions.mutate(user,id,op,bid);
                if(Boolean.TRUE.equals(res.ok())) {
                    JsonNode auc=res.payload().path("auction");
                    long num=auc.path("auctionNumber").asLong();
                    String title=auc.path("title").asText("");
                    logs.record("INFO","BID_PLACED",user.id(),bid.auctionId(),user.displayName()+" (@"+user.login()+") złożył(a) ofertę "+bid.amount()+" pkt na aukcji #"+num+(title.isBlank()?"":" („"+title+"”)"));
                }
                return res;
            }
            case "CANCEL_AUCTION" -> {
                Cancel cancel=Json.read(p,Cancel.class);
                Wire res=auctions.mutate(user,id,op,cancel);
                if(Boolean.TRUE.equals(res.ok())) {
                    long num=res.payload().path("auctionNumber").asLong();
                    String reason=AuthService.sanitizeSingleLine(cancel.reason(),200);
                    if(reason.isEmpty()) reason="brak powodu";
                    logs.record("WARN","AUCTION_CANCELLED",user.id(),cancel.auctionId(),user.displayName()+" (@"+user.login()+") anulował(a) aukcję #"+num+" — "+reason);
                }
                return res;
            }
            case "GET_COMMAND_RESULT" -> { return ok(id,db.read(c->commands.result(c,user.id(),uuid(p,"commandRequestId")))); }
            case "GET_WIN_NOTICE" -> {
                WinNotice win=db.read(c->auctions.repository().unreadWin(c,user.id()));
                return ok(id,win==null?Map.of():Map.of("win",win));
            }
            case "ACK_WIN_NOTICE" -> {
                UUID auction=uuid(p,"auctionId");
                db.transaction(c->{
                    auth.active(c,user.id(),true);
                    auctions.repository().acknowledgeWin(c,user.id(),auction,clock.instant());
                    return null;
                });
                return ok(id,Map.of());
            }
            case "LIST_AUCTIONS" -> {
                int size=pageSize(p,20),offset=offset(p);String view=optional(p,"view","active",20);
                if(p.path("mine").asBoolean(false))view="mine";
                if(view.equals("admin_all"))require(user.admin(),"FORBIDDEN","Wymagane uprawnienia administratora.");
                String selectedView=view;
                var sort=sort(p,AuctionRepository.CatalogSort.NEWEST);
                List<Auction> items=db.read(c->auctions.repository().catalog(c,user,selectedView,optional(p,"query","",120),optional(p,"category","",30),sort,offset,size+1));
                return page(id,items.stream().map(a->{var n=Json.node(a).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)n).remove("description");return n;}).toList(),offset,size);
            }
            case "GET_USER_STATS" -> {
                return ok(id,db.read(c->auctions.repository().userStats(c,user.id())));
            }
            case "GET_AUCTION_OUTCOME" -> {
                UUID auction=uuid(p,"auctionId");
                return ok(id,db.read(c->{
                    Auction a=auctions.repository().get(c,auction,false);
                    AuctionRepository.visible(a,user);
                    var summary=new LinkedHashMap<>(auctions.repository().outcomeSummary(c,auction));
                    summary.put("auctionId",a.auctionId());summary.put("status",a.status().name());
                    summary.put("startingPrice",a.startingPrice());summary.put("finalPrice",a.salePrice());
                    summary.put("bidCount",a.bidCount());summary.put("winnerId",a.winnerId());
                    summary.put("winnerName",a.status()==Status.FINISHED?a.leaderName():null);
                    return summary;
                }));
            }
            case "ADMIN_GET_AUDIT" -> {
                int size=pageSize(p,20),offset=offset(p);
                String source=optional(p,"source","",16);
                require(source.isEmpty()||source.equals("AUCTION")||source.equals("SECURITY"),"BAD_REQUEST","Nieprawidłowe źródło audytu.");
                return page(id,db.read(c->auctions.repository().adminAudit(c,source,offset,size+1)),offset,size);
            }
            case "ADMIN_SIMULATE_RACE" -> {
                require(!config.profile().equals("production"),"FORBIDDEN","Symulacja wyścigu ofert jest dostępna wyłącznie w profilu lokalnym.");
                UUID auction=uuid(p,"auctionId");
                var result=auctions.simulateRace(auction);
                logs.record("RACE_SIMULATED","Symulacja wyścigu ofert na aukcji #"+result.get("auctionNumber")+": przyjęto "+result.get("acceptedCount")+", odrzucono "+result.get("rejectedCount")+".");
                return ok(id,result);
            }
            case "GET_AUCTION","SUBSCRIBE_AUCTION" -> {
                UUID auction=uuid(p,"auctionId");boolean added=false;
                if(op.equals("SUBSCRIBE_AUCTION")) { require(session.subscriptions.contains(auction)||session.subscriptions.size()<4,"CAPACITY_REACHED","Możesz obserwować do 4 aukcji.");added=session.subscriptions.add(auction); }
                try { Auction a=db.read(c->auctions.repository().get(c,auction,false));AuctionRepository.visible(a,user);if(op.equals("SUBSCRIBE_AUCTION"))watcherNotifier.accept(auction);return ok(id,a); }
                catch(Exception e) { if(added)session.subscriptions.remove(auction);throw e; }
            }
            case "UNSUBSCRIBE_AUCTION" -> { UUID auction=uuid(p,"auctionId");session.subscriptions.remove(auction);watcherNotifier.accept(auction);return ok(id,Map.of()); }
            case "GET_BIDS" -> {
                UUID auction=uuid(p,"auctionId");long after=number(p,"afterSequence",0,Long.MAX_VALUE,0);int limit=pageSize(p,50);
                return ok(id,db.read(c->{Auction a=auctions.repository().get(c,auction,false);AuctionRepository.visible(a,user);var bids=auctions.repository().bids(c,auction,after,limit+1);boolean more=bids.size()>limit;var items=bids.subList(0,Math.min(limit,bids.size()));return Map.of("items",items,"hasMore",more,"nextSequence",items.isEmpty()?after:items.getLast().sequence());}));
            }
            case "ADMIN_CREATE_USER","ADMIN_SET_USER_STATUS" -> {
                Object input=op.equals("ADMIN_CREATE_USER")?Json.read(p,NewUser.class):Json.read(p,UserStatus.class);
                // Hashing is bounded and performed without holding a pooled connection.
                PasswordHasher.Hash hash=input instanceof NewUser n?auth.hash(n.password()):null;
                var outcome=db.transaction(c->{Sql.advisory(c,AuthService.ADMIN_LOCK);User active=auth.active(c,user.id(),true);return commands.execute(c,active,id,op,input,()->input instanceof NewUser n?auth.adminCreate(c,active,n,hash):auth.setStatus(c,active,(UserStatus)input));});
                if(!outcome.replayed()&&Boolean.TRUE.equals(outcome.response().ok())) {
                    if(input instanceof NewUser n) {
                        logs.record("INFO","ADMIN_CREATE_USER",user.id(),null,"Administrator @"+user.login()+" utworzył konto @"+AuthService.sanitizeSingleLine(n.login(),32)+" ("+n.role()+")");
                    } else if(input instanceof UserStatus s) {
                        if(!s.enabled()) auth.revoke(s.userId());
                        String cleanReason=AuthService.sanitizeSingleLine(s.reason(),200);
                        String reason=cleanReason.isEmpty()?"":" — "+cleanReason;
                        logs.record("WARN","ADMIN_USER_STATUS",user.id(),null,"Administrator @"+user.login()+(s.enabled()?" odblokował":" zablokował")+" konto #"+s.userId()+reason);
                    }
                }
                return outcome.response();
            }
            case "ADMIN_LIST_USERS" -> {
                int size=pageSize(p,20),offset=offset(p);
                var order=order(p,AuthService.UserOrder.ID);
                boolean descending=descending(p,false);
                return page(id,db.read(c->auth.users(c,optional(p,"query","",32),order,descending,offset,size+1)),offset,size);
            }
            case "ADMIN_GET_LOGS" -> {
                int size=pageSize(p,20),offset=offset(p);
                var order=order(p,LogService.LogOrder.RECEIVED_AT);
                Instant now=clock.instant(),to=instant(p,"to",now);
                Instant cutoff=to.isBefore(now)?to:now;
                var rows=logs.query(optional(p,"origin","",10),optional(p,"userId","",64),optional(p,"auctionId","",40),
                    optional(p,"level","",10),optional(p,"query","",120),instant(p,"from",Instant.parse("2000-01-01T00:00:00Z")),
                    cutoff,order,descending(p,true),offset,size+1);
                return page(id,rows,offset,size,Map.of("asOf",cutoff.toString()));
            }
            case "ADMIN_GET_CHAT_LOGS" -> {
                require(chat!=null,"UNSUPPORTED","Czat nie jest aktywny.");
                int size=pageSize(p,25),offset=offset(p);
                var rows=chat.adminLogs(optional(p,"scope","",16),optional(p,"user","",64),
                    optional(p,"auction","",40),optional(p,"query","",120),offset,size+1);
                return page(id,rows,offset,size);
            }
            case "LOG_BATCH" -> {
                JsonNode list=p.path("entries");require(list.isArray()&&list.size()<=50,"BAD_REQUEST","Nieprawidłowa paczka logów.");
                List<DurableLog.Entry> entries=new ArrayList<>();for(JsonNode entry:list)entries.add(Json.read(entry,DurableLog.Entry.class));
                return ok(id,Map.of("eventIds",logs.clientBatch(user.id(),entries)));
            }
            case "ADMIN_SERVER_STATS" -> { return ok(id,metrics.get()); }
            case "PHOTO_BEGIN" -> { return ok(id,photos.begin(user,Json.read(p,PhotoService.Begin.class))); }
            case "PHOTO_CHUNK" -> { return ok(id,photos.append(user,uuid(p,"uploadId"),number(p,"offset",0,PhotoService.MAX_BYTES,0),string(p,"base64",22000))); }
            case "PHOTO_FINISH" -> { return photos.finish(user,id,uuid(p,"uploadId")); }
            case "PHOTO_ABORT" -> { photos.abort(user,uuid(p,"uploadId"));return ok(id,Map.of()); }
            case "GET_PHOTO" -> { return ok(id,photos.info(user,uuid(p,"auctionId"))); }
            case "GET_PHOTO_CHUNK" -> { return ok(id,photos.chunk(user,uuid(p,"auctionId"),number(p,"version",1,Long.MAX_VALUE,1),number(p,"offset",0,PhotoService.MAX_BYTES,0))); }
            case "GET_REPORT_STATUS" -> { return ok(id,reports.status(user,uuid(p,"auctionId"))); }
            case "EXPORT_REPORT_START" -> { return ok(id,reports.start(user,uuid(p,"auctionId"))); }
            case "EXPORT_REPORT_CHUNK" -> { return ok(id,reports.chunk(user,uuid(p,"reportId"),number(p,"offset",0,Long.MAX_VALUE,0))); }
            case "LIST_CHAT_PEERS" -> {
                require(chat!=null,"UNSUPPORTED","Czat nie jest aktywny.");
                return ok(id,Map.of("items",chat.peers(user,onlineUsers.get())));
            }
            case "SEND_CHAT" -> {
                require(chat!=null,"UNSUPPORTED","Czat nie jest aktywny.");
                return ok(id,chat.send(user,optionalUuid(p,"auctionId"),optionalLong(p,"recipientId"),string(p,"body",500)));
            }
            case "GET_CHAT" -> {
                require(chat!=null,"UNSUPPORTED","Czat nie jest aktywny.");
                return ok(id,Map.of("items",chat.history(user,optionalUuid(p,"auctionId"),optionalLong(p,"peerId"),pageSize(p,60))));
            }
            default -> throw new BusinessException("BAD_REQUEST","Nieznane polecenie.");
        }
    }
    private Wire page(UUID id,List<?> rows,int offset,int size) {
        return page(id,rows,offset,size,Map.of());
    }
    private Wire page(UUID id,List<?> rows,int offset,int size,Map<String,Object> metadata) {
        int count=Math.min(size,rows.size());Wire result;
        var payload=new HashMap<>(metadata);
        do {
            payload.put("items",rows.subList(0,count));payload.put("nextOffset",offset+count);payload.put("hasMore",count<rows.size());
            result=ok(id,payload);
            if(Json.bytes(result).length<=60000)return result;
            count--;
        }while(count>0);
        throw new BusinessException("INTERNAL_ERROR","Nie można przygotować strony wyników.");
    }
    private Wire ok(UUID id,Object body) { return Wire.success(id,clock.instant(),body); }
    public static UUID uuid(JsonNode p,String name) { try { return UUID.fromString(string(p,name,36)); }catch(IllegalArgumentException e) { throw new BusinessException("BAD_REQUEST","Nieprawidłowy identyfikator."); } }
    private static UUID optionalUuid(JsonNode p,String name) {
        if(!p.hasNonNull(name)) return null;
        String raw=string(p,name,36);
        if(raw.isBlank()) return null;
        try { return UUID.fromString(raw); }catch(IllegalArgumentException e) { throw new BusinessException("BAD_REQUEST","Nieprawidłowy identyfikator."); }
    }
    private static Long optionalLong(JsonNode p,String name) {
        if(!p.hasNonNull(name)) return null;
        JsonNode n=p.get(name);
        require(n.isIntegralNumber()&&n.canConvertToLong()&&n.longValue()>0,"BAD_REQUEST","Nieprawidłowe pole: "+name);
        return n.longValue();
    }
    private static String string(JsonNode p,String name,int max) { JsonNode n=p.get(name);require(n!=null&&n.isTextual()&&n.textValue().length()<=max,"BAD_REQUEST","Nieprawidłowe pole: "+name);return n.textValue(); }
    private static String optional(JsonNode p,String name,String fallback,int max) { return p.hasNonNull(name)?string(p,name,max):fallback; }
    private static long number(JsonNode p,String name,long min,long max,long fallback) { if(!p.has(name))return fallback;JsonNode n=p.get(name);require(n.isIntegralNumber()&&n.canConvertToLong()&&n.longValue()>=min&&n.longValue()<=max,"BAD_REQUEST","Nieprawidłowe pole: "+name);return n.longValue(); }
    private static int pageSize(JsonNode p,int fallback) { return (int)number(p,"pageSize",1,100,number(p,"limit",1,100,fallback)); }
    private static int offset(JsonNode p) { return (int)number(p,"offset",0,1_000_000,0); }
    private static <T extends Enum<T>> T order(JsonNode p,T fallback) {
        try { return Enum.valueOf(fallback.getDeclaringClass(),optional(p,"orderBy",fallback.name(),32)); }
        catch(IllegalArgumentException e) { throw new BusinessException("BAD_REQUEST","Nieprawidłowa kolumna sortowania."); }
    }
    private static AuctionRepository.CatalogSort sort(JsonNode p,AuctionRepository.CatalogSort fallback) {
        try { return AuctionRepository.CatalogSort.valueOf(optional(p,"sort",fallback.name(),32)); }
        catch(IllegalArgumentException e) { throw new BusinessException("BAD_REQUEST","Nieprawidłowe sortowanie katalogu."); }
    }
    private static boolean descending(JsonNode p,boolean fallback) {
        JsonNode value=p.get("descending");
        if(value==null) return fallback;
        require(value.isBoolean(),"BAD_REQUEST","Nieprawidłowy kierunek sortowania.");
        return value.booleanValue();
    }
    private static Instant instant(JsonNode p,String name,Instant fallback) { try { return p.hasNonNull(name)?Instant.parse(string(p,name,40)):fallback; }catch(Exception e) { throw new BusinessException("BAD_REQUEST","Nieprawidłowa data."); } }
    private static boolean containsNulByte(JsonNode node) {
        if(node==null) return false;
        if(node.isTextual()) return node.textValue().indexOf('\u0000')>=0;
        if(node.isObject()) {
            for(var entry:node.properties()) {
                if(entry.getKey().indexOf('\u0000')>=0||containsNulByte(entry.getValue())) return true;
            }
        } else if(node.isArray()) {
            for(JsonNode item:node) {
                if(containsNulByte(item)) return true;
            }
        }
        return false;
    }
}
