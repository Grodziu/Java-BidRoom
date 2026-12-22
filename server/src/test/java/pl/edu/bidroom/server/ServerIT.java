package pl.edu.bidroom.server;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.*;
import pl.edu.bidroom.server.persistence.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class ServerIT {
    private ServerApp server;private ServerConfig config;private MutableClock clock;
    private final List<RpcConnection> sockets=new ArrayList<>();
    private final String password=UUID.randomUUID().toString();
    private static final class MutableClock extends Clock {
        final AtomicReference<Instant> value=new AtomicReference<>(Instant.parse("2026-11-10T10:00:00Z"));
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}@Override public Clock withZone(ZoneId zone){return this;}@Override public Instant instant(){return value.get();}
    }
    @BeforeEach void setup() throws Exception {
        String url=System.getenv("BIDROOM_TEST_DB_URL");assertNotNull(url,"Test integracyjny wymaga BIDROOM_TEST_DB_URL i prawdziwego PostgreSQL.");
        assertTrue(url.matches("jdbc:postgresql://[^/]+/bidroom_test"),"Dozwolona wyłącznie baza bidroom_test.");
        config=new ServerConfig("local","127.0.0.1",0,url,System.getenv("BIDROOM_DB_USER"),System.getenv("BIDROOM_DB_PASSWORD"),4,16,8,false,null,null,System.getenv("BIDROOM_COMMAND_HMAC_SECRET"),Path.of(System.getenv("BIDROOM_TEST_DATA_DIR")),"admin_test",password,false);
        try(Database db=new Database(config)) {
            assertEquals("bidroom_test",db.read(c->Sql.one(c,"SELECT current_database()",r->r.getString(1))));
            db.transaction(c->{
                Sql.update(c,"DROP TRIGGER IF EXISTS bidroom_test_failure ON auction_event");
                // Delete in foreign-key order to avoid rewriting table and index files at each setup.
                for(String table:List.of("chat_message","auction_win_ack","auction_photo","auction_report","diagnostic_log","security_audit",
                    "command_result","auction_event","bid","auction","app_user")) Sql.update(c,"DELETE FROM "+table);
                return null;
            });
        }
        clock=new MutableClock();server=new ServerApp(config,clock);
    }
    @AfterEach void cleanup() { sockets.forEach(RpcConnection::close);if(server!=null)server.close(); }
    private RpcConnection connect() throws Exception {
        RpcConnection c=new RpcConnection("127.0.0.1",server.port(),false,e->{});sockets.add(c);assertTrue(c.request("HELLO",Map.of("installationId",UUID.randomUUID())).ok());return c;
    }
    private RpcConnection user(String login) throws Exception {
        RpcConnection c=connect();c.request("REGISTER",new Registration(login,"Użytkownik "+login,password)).checked();c.request("LOGIN",new Credentials(login,password)).checked();return c;
    }
    private Auction draft(RpcConnection owner) throws Exception { return photo(owner,Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Aukcja testowa","Zażółć gęślą jaźń","BOOKS",100,10,null,90)).checked(),Auction.class)); }
    private byte[] image() throws Exception {var image=new java.awt.image.BufferedImage(32,24,java.awt.image.BufferedImage.TYPE_INT_RGB);var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",out);return out.toByteArray();}
    private Auction photo(RpcConnection client,Auction a) throws Exception {return PhotoTransfer.upload((op,p)->client.request(op,p).checked(),a,image());}
    private Auction published(RpcConnection owner) throws Exception { Auction d=draft(owner);return Json.read(owner.request("PUBLISH_AUCTION",new Publish(d.auctionId(),d.version())).checked(),Auction.class); }
    private Auction get(RpcConnection c,UUID id) throws Exception { return Json.read(c.request("GET_AUCTION",Map.of("auctionId",id)).checked(),Auction.class); }
    private void advance(long seconds) { clock.value.updateAndGet(t->t.plusSeconds(seconds));server.auctions().runtimes().wakeAll(); }
    private static void eventually(BooleanSupplier condition) throws Exception { long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!condition.getAsBoolean()&&System.nanoTime()<deadline)TimeUnit.MILLISECONDS.sleep(20);assertTrue(condition.getAsBoolean()); }
    @Test void twoEqualBidsRaceAndOnlyOneCommits() throws Exception {
        RpcConnection owner=user("owner"),one=user("first"),two=user("second");Auction a=published(owner);advance(50);
        CountDownLatch gate=new CountDownLatch(1);
        try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Wire> f1=executor.submit(()->{gate.await();return one.request("PLACE_BID",new PlaceBid(a.auctionId(),100));});
            Future<Wire> f2=executor.submit(()->{gate.await();return two.request("PLACE_BID",new PlaceBid(a.auctionId(),100));});gate.countDown();
            var replies=List.of(f1.get(10,TimeUnit.SECONDS),f2.get(10,TimeUnit.SECONDS));assertEquals(1,replies.stream().filter(Wire::ok).count());
        }
        Auction after=get(owner,a.auctionId());assertEquals(1,after.bidCount());assertEquals(100,after.currentPrice());assertEquals(clock.instant().plusSeconds(60),after.endAt());
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM bid",r->r.getLong(1))));
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM auction_event WHERE event_type='EXTENDED'",r->r.getLong(1))));
    }
    @Test void duplicateAcrossSocketsAndAfterRestartHasOneEffect() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder"),second=connect();
        second.request("LOGIN",new Credentials("bidder",password)).checked();Auction a=published(owner);advance(50);UUID id=UUID.randomUUID();PlaceBid bid=new PlaceBid(a.auctionId(),100);
        CountDownLatch gate=new CountDownLatch(1);Wire first;
        try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Wire> f1=executor.submit(()->{gate.await();return bidder.request(id,"PLACE_BID",bid);});Future<Wire> f2=executor.submit(()->{gate.await();return second.request(id,"PLACE_BID",bid);});gate.countDown();first=f1.get(10,TimeUnit.SECONDS);assertEquals(first,f2.get(10,TimeUnit.SECONDS));
        }
        assertTrue(first.ok());assertEquals("REQUEST_ID_CONFLICT",bidder.request(id,"PLACE_BID",new PlaceBid(a.auctionId(),110)).error().code());
        Map<String,Object> reordered=new LinkedHashMap<>();reordered.put("amount",100);reordered.put("auctionId",a.auctionId());assertEquals(first,bidder.request(id,"PLACE_BID",reordered));
        server.close();clock.value.updateAndGet(t->t.plusSeconds(70));server=new ServerApp(config,clock);RpcConnection again=connect();again.request("LOGIN",new Credentials("bidder",password)).checked();
        assertEquals(first,again.request(id,"PLACE_BID",bid));Auction after=get(again,a.auctionId());assertEquals(Status.FINISHED,after.status());assertEquals(1,after.bidCount());assertEquals(first.payload().path("endAt").asText(),after.endAt().toString());
        assertEquals("FOUND",again.request("GET_COMMAND_RESULT",Map.of("commandRequestId",id)).checked().path("status").asText());
    }
    @Test void oneAuctionLockDoesNotBlockAnother() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder");Auction a=published(owner),b=published(owner);
        try(var lease=server.auctions().runtimes().acquire(a.auctionId());ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Wire> independent=executor.submit(()->bidder.request("PLACE_BID",new PlaceBid(b.auctionId(),100)));
            assertTrue(independent.get(3,TimeUnit.SECONDS).ok());
        }
    }
    @Test void bidAndDeadlineUseFreshProtectedClock() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder");Auction a=published(owner);advance(85);
        assertTrue(bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),100)).ok());advance(6);
        assertEquals(Status.ACTIVE,get(owner,a.auctionId()).status());advance(29);
        Wire late=bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),110));assertFalse(late.ok());
        eventually(()->{try{return get(owner,a.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        assertEquals(1,get(owner,a.auctionId()).bidCount());
    }
    @Test void privateDraftStaysPrivateAfterCancelAndAdminChecks() throws Exception {
        RpcConnection owner=user("owner"),stranger=user("stranger");Auction d=draft(owner);
        assertEquals("NOT_FOUND",stranger.request("GET_AUCTION",Map.of("auctionId",d.auctionId())).error().code());
        owner.request("CANCEL_AUCTION",new Cancel(d.auctionId(),"Rezygnacja właściciela")).checked();
        assertEquals(0,stranger.request("LIST_AUCTIONS",Map.of("view","history")).checked().path("items").size());
        assertEquals("NOT_FOUND",stranger.request("EXPORT_REPORT_START",Map.of("auctionId",d.auctionId())).error().code());
        assertEquals("FORBIDDEN",stranger.request("ADMIN_LIST_USERS",Map.of()).error().code());
        RpcConnection publicClient=connect();Wire injected=publicClient.request("REGISTER",Map.of("login","intruder","displayName","Test","password",password,"role","ADMIN"));assertFalse(injected.ok());
        assertFalse(owner.request("REGISTER",new Registration("OWNER","Duplikat",password)).ok());
    }
    @Test void accountBlockRevokesSessionAndLastAdminIsProtected() throws Exception {
        RpcConnection user=user("bidder"),admin=connect();JsonNodeHolder info=new JsonNodeHolder(admin.request("LOGIN",new Credentials("admin_test",password)).checked());
        Long adminId=info.node.path("user").path("id").asLong();
        assertEquals("FORBIDDEN",admin.request("ADMIN_SET_USER_STATUS",new UserStatus(adminId,false,"Próba blokady")).error().code());
        var list=admin.request("ADMIN_LIST_USERS",Map.of("query","bidder")).checked();Long id=list.path("items").get(0).path("id").asLong();
        admin.request("ADMIN_SET_USER_STATUS",new UserStatus(id,false,"Blokada testowa")).checked();eventually(()->!user.isOpen());
        assertEquals("INVALID_CREDENTIALS",connect().request("LOGIN",new Credentials("bidder",password)).error().code());
    }
    private record JsonNodeHolder(com.fasterxml.jackson.databind.JsonNode node) { }
    @Test void accountOrderingIsNumericAndAppliedBeforePagination() throws Exception {
        RpcConnection admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        List<User> created=new ArrayList<>();
        for(int i=4;i>=1;i--) {
            var input=new NewUser("order-"+i,"Konto "+i,password,"USER");
            created.add(Json.read(admin.request("ADMIN_CREATE_USER",input).checked(),User.class));
        }
        var first=admin.request("ADMIN_LIST_USERS",Map.of("query","order-","pageSize",2)).checked();
        var second=admin.request("ADMIN_LIST_USERS",Map.of("query","order-","pageSize",2,"offset",first.path("nextOffset").asInt())).checked();
        assertTrue(first.path("hasMore").asBoolean());
        assertFalse(second.path("hasMore").asBoolean());
        assertEquals(created.subList(0,2).stream().map(User::id).toList(),accountIds(first));
        assertEquals(created.subList(2,4).stream().map(User::id).toList(),accountIds(second));
        var descending=admin.request("ADMIN_LIST_USERS",Map.of("query","order-","orderBy","ID","descending",true,"pageSize",2)).checked();
        assertEquals(List.of(created.get(3).id(),created.get(2).id()),accountIds(descending));
        var byLogin=admin.request("ADMIN_LIST_USERS",Map.of("query","order-","orderBy","LOGIN","pageSize",2)).checked();
        assertEquals(accountIds(descending),accountIds(byLogin));
        assertEquals("BAD_REQUEST",admin.request("ADMIN_LIST_USERS",Map.of("orderBy","unknown")).error().code());
    }

    private static List<Long> accountIds(JsonNode page) {
        return page.path("items").valueStream().map(n->n.path("id").asLong()).toList();
    }

    @Test void logPagingUsesTimeOrderAndKeepsTheOriginalWindow() throws Exception {
        RpcConnection admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        UUID auction=UUID.randomUUID();Instant base=clock.instant().minusSeconds(10);
        addLog(auction,"earliest",base.plusSeconds(5),base);
        addLog(auction,"middle",base.plusSeconds(2),base.plusSeconds(1));
        addLog(auction,"latest",null,base.plusSeconds(2));
        var first=admin.request("ADMIN_GET_LOGS",Map.of("auctionId",auction,"pageSize",1)).checked();
        assertEquals("latest",first.path("items").get(0).path("message").asText());
        assertTrue(first.path("hasMore").asBoolean());
        advance(2);addLog(auction,"after page",base,clock.instant());
        var next=admin.request("ADMIN_GET_LOGS",Map.of("auctionId",auction,"pageSize",1,
            "offset",first.path("nextOffset").asInt(),"to",first.path("asOf").asText())).checked();
        assertEquals("middle",next.path("items").get(0).path("message").asText());
        var clientTime=admin.request("ADMIN_GET_LOGS",Map.of("auctionId",auction,"orderBy","CLIENT_OCCURRED_AT",
            "descending",false,"to",first.path("asOf").asText())).checked();
        assertEquals(List.of("middle","earliest","latest"),clientTime.path("items").valueStream().map(n->n.path("message").asText()).toList());
        assertEquals("BAD_REQUEST",admin.request("ADMIN_GET_LOGS",Map.of("descending","false")).error().code());
    }

    private void addLog(UUID auction,String message,Instant clientTime,Instant receivedAt) throws Exception {
        server.database().transaction(c->Sql.update(c,"""
            INSERT INTO diagnostic_log(id,origin,origin_instance_id,event_id,client_occurred_at,received_at,level,event_type,auction_id,message)
            VALUES (?,'SERVER',?,?,?,?, 'INFO','ORDER_TEST',?,?)
            """,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),clientTime,receivedAt,auction,message));
    }

    @Test void reportAndClientLogsAreDurableAndDeduplicated() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder");Auction a=published(owner);advance(70);bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),150)).checked();advance(51);
        eventually(()->{try{return get(owner,a.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        var entry=new DurableLog.Entry(UUID.randomUUID(),UUID.randomUUID(),clock.instant(),"INFO","TEST_EVENT",a.auctionId(),null,"Połączono");
        for(int i=0;i<2;i++)bidder.request("LOG_BATCH",Map.of("entries",List.of(entry))).checked();
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM diagnostic_log WHERE origin='CLIENT'",r->r.getLong(1))));
        var export=owner.request("EXPORT_REPORT_START",Map.of("auctionId",a.auctionId())).checked();UUID report=UUID.fromString(export.path("reportId").asText());
        assertEquals("REPORT_EXPIRED",bidder.request("EXPORT_REPORT_CHUNK",Map.of("reportId",report,"offset",0)).error().code());
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();long offset=0;
        while(true) { var chunk=owner.request("EXPORT_REPORT_CHUNK",Map.of("reportId",report,"offset",offset)).checked();bytes.write(Base64.getDecoder().decode(chunk.path("base64").asText()));offset=chunk.path("nextOffset").asLong();if(chunk.path("eof").asBoolean())break; }
        assertEquals(export.path("bytes").asLong(),bytes.size());assertEquals(export.path("sha256").asText(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())));
        String text=bytes.toString(java.nio.charset.StandardCharsets.UTF_8);assertTrue(text.contains("150 pkt"));assertTrue(text.contains("PRZEDŁUŻENIA"));assertFalse(text.contains(password));
    }
    @Test void sqlFailureRollsBackBidExtensionAndResultTogether() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder");Auction a=published(owner);advance(70);
        server.database().transaction(c->{Sql.update(c,"CREATE OR REPLACE FUNCTION bidroom_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test fault'; END $$");Sql.update(c,"CREATE TRIGGER bidroom_test_failure BEFORE INSERT ON auction_event FOR EACH ROW EXECUTE FUNCTION bidroom_test_failure()");return null;});
        UUID request=UUID.randomUUID();try { Wire reply=bidder.request(request,"PLACE_BID",new PlaceBid(a.auctionId(),100));assertFalse(reply.ok()); }catch(IOException expected) { }
        try(Database independent=new Database(config)) {
            Auction after=independent.read(c->new AuctionRepository().get(c,a.auctionId(),false));assertEquals(0,after.bidCount());assertEquals(a.endAt(),after.endAt());assertEquals(a.version(),after.version());
            assertEquals(0L,independent.<Long>read(c->Sql.one(c,"SELECT count(*) FROM command_result WHERE request_id=?",r->r.getLong(1),request)));
        }
    }
    @Test void secondServerRejectedAndMalformedSocketReleasesCapacity() throws Exception {
        assertThrows(IllegalStateException.class,()->new ServerApp(config,clock));
        try(Socket malformed=new Socket("127.0.0.1",server.port())) { malformed.getOutputStream().write(ByteBuffer.allocate(4).putInt(Integer.MAX_VALUE).array());malformed.setSoTimeout(2000);assertEquals(-1,malformed.getInputStream().read()); }
        eventually(()->server.clientCount()==0);try(RpcConnection c=connect()) { assertTrue(c.request("PING",Map.of()).ok()); }
    }
    @Test void concurrentRegistrationRespectsNormalizedLogin() throws Exception {
        RpcConnection one=connect(),two=connect();CountDownLatch gate=new CountDownLatch(1);
        try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Wire> first=executor.submit(()->{gate.await();return one.request("REGISTER",new Registration("Same.Login","Pierwszy",password));});
            Future<Wire> second=executor.submit(()->{gate.await();return two.request("REGISTER",new Registration("same.login","Drugi",password));});gate.countDown();
            assertEquals(1,List.of(first.get(10,TimeUnit.SECONDS),second.get(10,TimeUnit.SECONDS)).stream().filter(Wire::ok).count());
        }
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM app_user WHERE login_normalized='same.login'",r->r.getLong(1))));
    }
    @Test void scheduledAndEmptyAuctionsFinishOnceAndReleaseCapacity() throws Exception {
        RpcConnection owner=user("owner");
        Auction d=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Zaplanowana aukcja","","OTHER",100,10,clock.instant().plusSeconds(30),60)).checked(),Auction.class);
        d=photo(owner,d);Auction a=Json.read(owner.request("PUBLISH_AUCTION",new Publish(d.auctionId(),d.version())).checked(),Auction.class);assertEquals(Status.SCHEDULED,a.status());
        advance(30);eventually(()->{try{return get(owner,a.auctionId()).status()==Status.ACTIVE;}catch(Exception e){return false;}});
        advance(60);eventually(()->{try{return get(owner,a.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        Auction ended=get(owner,a.auctionId());assertNull(ended.winnerId());assertNull(ended.salePrice());eventually(()->server.auctions().liveCount()==0);
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM auction_event WHERE event_type='FINISHED'",r->r.getLong(1))));
    }
    @Test void concurrentAdminBlocksCannotRemoveLastAdmin() throws Exception {
        RpcConnection admin1=connect();User first=Json.read(admin1.request("LOGIN",new Credentials("admin_test",password)).checked().path("user"),User.class);
        User second=Json.read(admin1.request("ADMIN_CREATE_USER",new NewUser("admin_two","Drugi administrator",password,"ADMIN")).checked(),User.class);
        RpcConnection admin2=connect();admin2.request("LOGIN",new Credentials("admin_two",password)).checked();CountDownLatch gate=new CountDownLatch(1);
        try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Void> one=()->{gate.await();try{admin1.request("ADMIN_SET_USER_STATUS",new UserStatus(second.id(),false,"Próba równoczesna"));}catch(IOException ignored){}return null;};
            Callable<Void> two=()->{gate.await();try{admin2.request("ADMIN_SET_USER_STATUS",new UserStatus(first.id(),false,"Próba równoczesna"));}catch(IOException ignored){}return null;};
            var a=executor.submit(one);var b=executor.submit(two);gate.countDown();a.get(10,TimeUnit.SECONDS);b.get(10,TimeUnit.SECONDS);
        }
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM app_user WHERE role='ADMIN' AND enabled",r->r.getLong(1))));
    }
    @Test void cancellationAndBidShareOneSerializationOrder() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder"),admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();Auction a=published(owner);advance(70);
        CountDownLatch gate=new CountDownLatch(1);Wire bid;
        try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Wire> first=executor.submit(()->{gate.await();return bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),100));});Future<Wire> second=executor.submit(()->{gate.await();return admin.request("CANCEL_AUCTION",new Cancel(a.auctionId(),"Test porządku operacji"));});gate.countDown();bid=first.get(10,TimeUnit.SECONDS);assertTrue(second.get(10,TimeUnit.SECONDS).ok());
        }
        Auction after=get(owner,a.auctionId());assertEquals(Status.CANCELLED,after.status());assertNull(after.winnerId());assertEquals(Boolean.TRUE.equals(bid.ok())?1:0,after.bidCount());assertFalse(bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),110)).ok());
    }
    @Test void capacityIsReleasedOnlyWhenLifecycleEnds() throws Exception {
        RpcConnection owner=user("owner"),admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();List<Auction> all=new ArrayList<>();for(int i=0;i<8;i++)all.add(published(owner));
        Auction extra=draft(owner);assertEquals("CAPACITY_REACHED",owner.request("PUBLISH_AUCTION",new Publish(extra.auctionId(),extra.version())).error().code());assertEquals(Status.DRAFT,get(owner,extra.auctionId()).status());
        admin.request("CANCEL_AUCTION",new Cancel(all.getFirst().auctionId(),"Zwolnienie miejsca")).checked();eventually(()->server.auctions().liveCount()==7);
        assertTrue(owner.request("PUBLISH_AUCTION",new Publish(extra.auctionId(),extra.version())).ok());
    }
    @Test void lossOfInstanceLockStopsServiceAndRestartReconciles() throws Exception {
        RpcConnection owner=user("owner");Auction a=published(owner);
        Boolean terminated=server.database().read(c->Sql.one(c,"SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype='advisory' AND objid=710000 AND granted",r->r.getBoolean(1)));assertTrue(terminated);
        eventually(()->!server.isHealthy());assertThrows(IOException.class,()->owner.request("CREATE_DRAFT",new Draft(null,0,"Niedozwolona","","OTHER",1,1,null,60)));
        server.close();advance(100);server=new ServerApp(config,clock);RpcConnection again=connect();again.request("LOGIN",new Credentials("owner",password)).checked();assertEquals(Status.FINISHED,get(again,a.auctionId()).status());
    }
    @Test void lostResponseAfterCommitIsRecoveredWithoutSecondBid() throws Exception {
        RpcConnection owner=user("owner"),bidder=user("bidder");Auction a=published(owner);advance(70);UUID request=UUID.randomUUID();
        try(Socket raw=new Socket("127.0.0.1",server.port())) {
            raw.getOutputStream().write(FrameCodec.encode(Wire.request(UUID.randomUUID(),"HELLO",Map.of())));FrameCodec.read(raw,5000).checked();
            raw.getOutputStream().write(FrameCodec.encode(Wire.request(UUID.randomUUID(),"LOGIN",new Credentials("bidder",password))));FrameCodec.read(raw,5000).checked();
            raw.getOutputStream().write(FrameCodec.encode(Wire.request(request,"PLACE_BID",new PlaceBid(a.auctionId(),100))));raw.getOutputStream().flush();
            eventually(()->{try{return server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM command_result WHERE request_id=?",r->r.getLong(1),request))==1;}catch(Exception e){return false;}});
            // Intentionally close without consuming the committed response.
        }
        Wire replay=bidder.request(request,"PLACE_BID",new PlaceBid(a.auctionId(),100));assertTrue(replay.ok());Auction current=get(owner,a.auctionId());assertEquals(1,current.bidCount());assertEquals(clock.instant().plusSeconds(50),current.endAt());
    }
    @Test void lostJdbcCommitAcknowledgementStopsServerAndReplayRecoversOneBid() throws Exception {
        server.close();
        try (PgCommitFaultProxy proxy = new PgCommitFaultProxy(config.dbUrl())) {
            ServerConfig throughProxy = new ServerConfig(config.profile(),config.host(),config.port(),proxy.jdbcUrl(),
                config.dbUser(),config.dbPassword(),config.poolSize(),config.maxClients(),config.maxAuctions(),
                config.tls(),config.keyStore(),config.keyPassword(),config.hmacSecret(),config.dataDir(),
                config.adminLogin(),config.adminPassword(),false);
            server = new ServerApp(throughProxy,clock);
            RpcConnection owner=user("owner"),bidder=user("bidder");Auction auction=published(owner);advance(70);
            UUID request=UUID.randomUUID();PlaceBid input=new PlaceBid(auction.auctionId(),100);
            proxy.arm();
            try {
                Wire uncertain=bidder.request(request,"PLACE_BID",input);
                assertFalse(uncertain.ok(),"JDBC has not confirmed the commit");
                assertEquals("RESULT_UNKNOWN",uncertain.error().code());
            } catch (IOException expected) { /* fail-stop can close the socket before the response */ }
            assertTrue(proxy.awaitDropped(),"The actual PostgreSQL COMMIT acknowledgement must be intercepted");
            eventually(()->!server.isHealthy());
            Wire committed;
            try (Database independent=new Database(config)) {
                Auction persisted=independent.read(c->new AuctionRepository().get(c,auction.auctionId(),false));
                assertEquals(1,persisted.bidCount());assertEquals(auction.version()+1,persisted.version());
                assertEquals(clock.instant().plusSeconds(50),persisted.endAt());
                assertEquals(1L,independent.<Long>read(c->Sql.one(c,"SELECT count(*) FROM bid WHERE auction_id=?",r->r.getLong(1),auction.auctionId())));
                assertEquals(1L,independent.<Long>read(c->Sql.one(c,"SELECT count(*) FROM auction_event WHERE auction_id=? AND event_type='EXTENDED'",r->r.getLong(1),auction.auctionId())));
                String saved=independent.read(c->Sql.one(c,"SELECT result::text FROM command_result WHERE request_id=?",r->r.getString(1),request));
                assertNotNull(saved);committed=Json.MAPPER.readValue(saved,Wire.class);assertTrue(committed.ok());
            }
            server.close();advance(51);server=new ServerApp(config,clock);
            RpcConnection reconnected=connect();reconnected.request("LOGIN",new Credentials("bidder",password)).checked();
            assertEquals(committed,reconnected.request(request,"PLACE_BID",input));
            assertEquals(Json.node(committed),reconnected.request("GET_COMMAND_RESULT",Map.of("commandRequestId",request)).checked().path("result"));
            Auction recovered=get(reconnected,auction.auctionId());assertEquals(Status.FINISHED,recovered.status());
            assertEquals(1,recovered.bidCount());assertEquals(committed.payload().path("endAt").asText(),recovered.endAt().toString());
            assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM auction_event WHERE auction_id=? AND event_type='EXTENDED'",r->r.getLong(1),auction.auctionId())));
        }
    }
    @Test void unsupportedProtocolReturnsReasonAndClosesOnlyThatSocket() throws Exception {
        try(Socket raw=new Socket("127.0.0.1",server.port())) {
            Wire incompatible=new Wire(99,"REQUEST",UUID.randomUUID(),"HELLO",null,null,Json.node(Map.of()),null,null);
            raw.getOutputStream().write(FrameCodec.encode(incompatible));assertEquals("PROTOCOL_UNSUPPORTED",FrameCodec.read(raw,5000).error().code());
            raw.setSoTimeout(2000);assertEquals(-1,raw.getInputStream().read());
        }
        eventually(()->server.clientCount()==0);assertTrue(connect().request("PING",Map.of()).ok());
    }
    @Test void largeReportUsesBoundedChunksAndExpiredHandleIsRejected() throws Exception {
        RpcConnection owner=user("owner"),bidder=connect();String displayName="Łucja Żółć - pracownia projektowa Politechniki";
        bidder.request("REGISTER",new Registration("bidder",displayName,password)).checked();bidder.request("LOGIN",new Credentials("bidder",password)).checked();Auction a=published(owner);
        for(int i=0;i<1050;i++)bidder.request("PLACE_BID",new PlaceBid(a.auctionId(),100+i*10L)).checked();
        advance(120);eventually(()->{try{return get(owner,a.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        var export=owner.request("EXPORT_REPORT_START",Map.of("auctionId",a.auctionId())).checked();assertTrue(export.path("bytes").asLong()>65536);
        UUID id=UUID.fromString(export.path("reportId").asText());ByteArrayOutputStream output=new ByteArrayOutputStream();long offset=0;int chunks=0;
        while(true) {
            Wire response=owner.request("EXPORT_REPORT_CHUNK",Map.of("reportId",id,"offset",offset));assertTrue(FrameCodec.encode(response).length<=65540);
            var chunk=response.checked();byte[] bytes=Base64.getDecoder().decode(chunk.path("base64").asText());assertTrue(bytes.length<=16384);output.write(bytes);offset=chunk.path("nextOffset").asLong();chunks++;if(chunk.path("eof").asBoolean())break;
        }
        assertTrue(chunks>4);assertEquals(export.path("bytes").asLong(),output.size());assertEquals(export.path("sha256").asText(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(output.toByteArray())));
        String report=output.toString(java.nio.charset.StandardCharsets.UTF_8);assertTrue(report.lines().anyMatch(line->line.startsWith("1050 | "+displayName+" (#")&&line.contains(" | 10590 pkt | ")));
        var expiring=owner.request("EXPORT_REPORT_START",Map.of("auctionId",a.auctionId())).checked();advance(301);
        assertEquals("REPORT_EXPIRED",owner.request("EXPORT_REPORT_CHUNK",Map.of("reportId",expiring.path("reportId").asText(),"offset",0)).error().code());
    }
    @Test void photosArePrivateValidatedAndImmutableAfterPublication() throws Exception {
        RpcConnection owner=user("owner"),stranger=user("stranger");
        Auction empty=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Zdjęcie testowe","","OTHER",100,10,null,90)).checked(),Auction.class);
        assertEquals("PHOTO_REQUIRED",owner.request("PUBLISH_AUCTION",new Publish(empty.auctionId(),empty.version())).error().code());
        byte[] image=image();String sha=pl.edu.bidroom.server.service.PhotoService.sha(image);
        var begin=Map.of("auctionId",empty.auctionId(),"expectedVersion",empty.version(),"bytes",image.length,"sha256",sha);
        assertEquals("FORBIDDEN",stranger.request("PHOTO_BEGIN",begin).error().code());
        assertEquals("NOT_FOUND",stranger.request("GET_PHOTO",Map.of("auctionId",empty.auctionId())).error().code());
        Auction pictured=photo(owner,empty);assertEquals(1,pictured.photoVersion());assertEquals(empty.version()+1,pictured.version());
        byte[] downloaded=PhotoTransfer.download((op,p)->owner.request(op,p).checked(),pictured);
        assertEquals(32,javax.imageio.ImageIO.read(new ByteArrayInputStream(downloaded)).getWidth());
        Auction active=Json.read(owner.request("PUBLISH_AUCTION",new Publish(pictured.auctionId(),pictured.version())).checked(),Auction.class);
        assertArrayEquals(downloaded,PhotoTransfer.download((op,p)->stranger.request(op,p).checked(),active));
        assertEquals("FORBIDDEN",owner.request("PHOTO_BEGIN",Map.of("auctionId",active.auctionId(),"expectedVersion",active.version(),"bytes",image.length,"sha256",sha)).error().code());
        Auction other=draft(owner);byte[] invalid="This is not a photograph".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var opened=owner.request("PHOTO_BEGIN",Map.of("auctionId",other.auctionId(),"expectedVersion",other.version(),"bytes",invalid.length,"sha256",pl.edu.bidroom.server.service.PhotoService.sha(invalid))).checked();
        String upload=opened.path("uploadId").asText();var chunk=Map.of("uploadId",upload,"offset",0,"base64",Base64.getEncoder().encodeToString(invalid));
        assertEquals("PHOTO_EXPIRED",stranger.request("PHOTO_CHUNK",chunk).error().code());owner.request("PHOTO_CHUNK",chunk).checked();
        assertEquals("BAD_REQUEST",owner.request("PHOTO_CHUNK",chunk).error().code());
        assertEquals("VALIDATION_ERROR",owner.request("PHOTO_FINISH",Map.of("uploadId",upload)).error().code());assertEquals(other.photoVersion(),get(owner,other.auctionId()).photoVersion());
    }
    @Test void photoCommitReplayHasOneEffect() throws Exception {
        RpcConnection owner=user("owner");Auction a=draft(owner);byte[] image=image();
        var opened=owner.request("PHOTO_BEGIN",Map.of("auctionId",a.auctionId(),"expectedVersion",a.version(),"bytes",image.length,"sha256",pl.edu.bidroom.server.service.PhotoService.sha(image))).checked();String upload=opened.path("uploadId").asText();
        owner.request("PHOTO_CHUNK",Map.of("uploadId",upload,"offset",0,"base64",Base64.getEncoder().encodeToString(image))).checked();UUID request=UUID.randomUUID();
        Wire first=owner.request(request,"PHOTO_FINISH",Map.of("uploadId",upload));first.checked();assertEquals(first,owner.request(request,"PHOTO_FINISH",Map.of("uploadId",upload)));
        assertEquals(a.photoVersion()+1,get(owner,a.auctionId()).photoVersion());assertEquals(a.version()+1,get(owner,a.auctionId()).version());
    }
    @Test void reportsAppearWithoutDownloadAndRecoverMissingFiles() throws Exception {
        RpcConnection owner=user("owner");Auction a=published(owner);advance(100);
        eventually(()->{try{return server.database().read(c->Sql.one(c,"SELECT count(*) FROM auction_report WHERE auction_id=?",r->r.getInt(1),a.auctionId()))==1;}catch(Exception e){return false;}});
        String filename=server.database().read(c->Sql.one(c,"SELECT filename FROM auction_report WHERE auction_id=?",r->r.getString(1),a.auctionId()));
        assertTrue(filename.startsWith("aukcja-"+a.auctionNumber()+"-"));Path file=config.dataDir().resolve("reports").resolve(filename);assertTrue(Files.readString(file).contains("Brak ofert i zwycięzcy"));
        eventually(()->{try{return Files.readString(file.getParent().resolve("raport-ogolny.txt")).contains(filename);}catch(Exception e){return false;}});
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM diagnostic_log WHERE auction_id=? AND event_type='REPORT_GENERATED'",r->r.getLong(1),a.auctionId())));
        server.close();Files.delete(file);server=new ServerApp(config,clock);eventually(()->Files.isRegularFile(file));
        RpcConnection again=connect();again.request("LOGIN",new Credentials("owner",password)).checked();assertTrue(again.request("GET_REPORT_STATUS",Map.of("auctionId",a.auctionId())).checked().path("ready").asBoolean());
        assertEquals(1L,server.database().<Long>read(c->Sql.one(c,"SELECT count(*) FROM auction_report WHERE auction_id=?",r->r.getLong(1),a.auctionId())));
    }
    @Test void administratorSeesActualTaskThreadsAndUsersCannot() throws Exception {
        RpcConnection owner=user("owner"),admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();Auction a=published(owner);
        assertEquals("FORBIDDEN",owner.request("ADMIN_SERVER_STATS",Map.of()).error().code());
        eventually(()->{try{return admin.request("ADMIN_SERVER_STATS",Map.of()).checked().path("tasks").path("roles").path("AUCTION").asInt()==1;}catch(Exception e){return false;}});
        var metrics=admin.request("ADMIN_SERVER_STATS",Map.of()).checked();assertEquals(2,metrics.path("clients").asInt());assertTrue(metrics.path("heapUsedBytes").asLong()>0);
        for(var item:metrics.path("tasks").path("items")){assertTrue(item.path("threadId").asLong()>0);assertTrue(item.path("virtual").asBoolean());}
        advance(100);eventually(()->{try{return admin.request("ADMIN_SERVER_STATS",Map.of()).checked().path("tasks").path("roles").path("AUCTION").asInt()==0;}catch(Exception e){return false;}});
    }
    @Test void demoAuctionsUseNormalPublicationAndKeepLiveOffersAcrossRestart() throws Exception {
        server.close();
        ServerConfig demoConfig = new ServerConfig(config.profile(),config.host(),config.port(),config.dbUrl(),
            config.dbUser(),config.dbPassword(),config.poolSize(),config.maxClients(),config.maxAuctions(),
            config.tls(),config.keyStore(),config.keyPassword(),config.hmacSecret(),config.dataDir(),
            config.adminLogin(),config.adminPassword(),true);
        server = new ServerApp(demoConfig,clock);
        RpcConnection bidder = user("demo_bidder");
        var active = bidder.request("LIST_AUCTIONS",Map.of("view","active")).checked().path("items");
        var scheduled = bidder.request("LIST_AUCTIONS",Map.of("view","scheduled")).checked().path("items");
        assertEquals(3,active.size());
        assertEquals(3,scheduled.size());
        Auction notebook = active.valueStream().map(n -> Json.read(n,Auction.class))
            .filter(a -> a.title().startsWith("Notes A5")).findFirst().orElseThrow();
        assertTrue(active.valueStream().anyMatch(n -> n.path("title").asText().contains("Klawiatura mechaniczna")));
        assertTrue(notebook.ownerName().contains("Sklep Politechniki Krakowskiej"));
        assertTrue(notebook.photoVersion()>0);
        assertTrue(PhotoTransfer.download((op,payload) -> bidder.request(op,payload).checked(),notebook).length>1000);
        assertEquals(6,server.auctions().liveCount());
        bidder.request("PLACE_BID",new PlaceBid(notebook.auctionId(),notebook.startingPrice())).checked();
        server.close();
        server = new ServerApp(demoConfig,clock);
        RpcConnection restored = connect();
        restored.request("LOGIN",new Credentials("demo_bidder",password)).checked();
        Auction retained = get(restored,notebook.auctionId());
        assertEquals(notebook.endAt(),retained.endAt());
        assertEquals(1,retained.bidCount());
        assertEquals(6,server.auctions().liveCount());
        assertEquals(6L,server.database().<Long>read(c -> Sql.one(c,
            "SELECT count(*) FROM auction WHERE demo_product_key IS NOT NULL",r -> r.getLong(1))));

        server.close();
        clock.value.updateAndGet(t -> t.plusSeconds(241));
        server = new ServerApp(demoConfig,clock);
        RpcConnection later = connect();
        later.request("LOGIN",new Credentials("demo_bidder",password)).checked();
        assertEquals(Status.FINISHED,get(later,notebook.auctionId()).status());
        assertEquals(6,server.auctions().liveCount());
        assertEquals(7L,server.database().<Long>read(c -> Sql.one(c,
            "SELECT count(*) FROM auction WHERE demo_product_key IS NOT NULL",r -> r.getLong(1))));
    }

    @Test void winIsPrivateAndSurvivesRestartUntilWinnerAcknowledgesIt() throws Exception {
        RpcConnection owner = user("owner"), winner = user("winner"), other = user("observer");
        BlockingQueue<Wire> events = new LinkedBlockingQueue<>();
        RpcConnection observingWinner = new RpcConnection("127.0.0.1",server.port(),false,events::add);
        sockets.add(observingWinner);
        observingWinner.request("HELLO",Map.of()).checked();
        observingWinner.request("LOGIN",new Credentials("winner",password)).checked();
        Auction won = published(owner), cancelled = published(owner), empty = published(owner);
        winner.request("PLACE_BID",new PlaceBid(won.auctionId(),100)).checked();
        winner.request("PLACE_BID",new PlaceBid(cancelled.auctionId(),100)).checked();
        RpcConnection admin = connect();
        admin.request("LOGIN",new Credentials(config.adminLogin(),password)).checked();
        admin.request("CANCEL_AUCTION",new Cancel(cancelled.auctionId(),"Test anulowania")).checked();
        assertFalse(winner.request("GET_WIN_NOTICE",Map.of()).checked().has("win"));
        advance(91);
        Wire event;
        do {
            event = events.poll(3,TimeUnit.SECONDS);
            assertNotNull(event,"Zalogowany zwycięzca powinien otrzymać sygnał bez subskrypcji aukcji");
        } while (!"WIN_AVAILABLE".equals(event.eventType()));
        assertEquals(Status.FINISHED,get(winner,won.auctionId()).status());
        assertFalse(other.request("GET_WIN_NOTICE",Map.of()).checked().has("win"));
        other.request("ACK_WIN_NOTICE",Map.of("auctionId",won.auctionId())).checked();

        server.close();
        server = new ServerApp(config,clock);
        RpcConnection restored = connect();
        restored.request("LOGIN",new Credentials("winner",password)).checked();
        WinNotice notice = Json.read(restored.request("GET_WIN_NOTICE",Map.of()).checked().path("win"),WinNotice.class);
        assertEquals(won.auctionId(),notice.auctionId());
        assertEquals(100L,notice.amount());
        assertEquals(Status.FINISHED,get(restored,empty.auctionId()).status());
        for (int i=0;i<2;i++) restored.request("ACK_WIN_NOTICE",Map.of("auctionId",won.auctionId())).checked();
        assertFalse(restored.request("GET_WIN_NOTICE",Map.of()).checked().has("win"));
    }

    @Test void outbidWatchersSortingStatsAndAuditWorkTogether() throws Exception {
        RpcConnection owner=user("owner");
        BlockingQueue<Wire> bidder1Events=new LinkedBlockingQueue<>();
        RpcConnection bidder1=new RpcConnection("127.0.0.1",server.port(),false,bidder1Events::add);
        sockets.add(bidder1);
        bidder1.request("HELLO",Map.of()).checked();
        bidder1.request("REGISTER",new Registration("bidder1","Pierwszy licytujący",password)).checked();
        bidder1.request("LOGIN",new Credentials("bidder1",password)).checked();
        RpcConnection bidder2=user("bidder2");

        Auction shortAuction=published(owner);
        Auction longDraft=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Długa aukcja","","ELECTRONICS",200,20,null,600)).checked(),Auction.class);
        longDraft=photo(owner,longDraft);
        Auction longAuction=Json.read(owner.request("PUBLISH_AUCTION",new Publish(longDraft.auctionId(),longDraft.version())).checked(),Auction.class);

        bidder1.request("SUBSCRIBE_AUCTION",Map.of("auctionId",shortAuction.auctionId())).checked();
        bidder2.request("SUBSCRIBE_AUCTION",Map.of("auctionId",shortAuction.auctionId())).checked();
        boolean sawTwoWatchers=false;
        long watchDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!sawTwoWatchers&&System.nanoTime()<watchDeadline) {
            Wire ev=bidder1Events.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"AUCTION_WATCHERS".equals(ev.eventType())&&ev.payload().path("count").asInt()==2) sawTwoWatchers=true;
        }
        assertTrue(sawTwoWatchers,"Obserwator powinien otrzymać licznik 2 oglądających");

        bidder1.request("PLACE_BID",new PlaceBid(shortAuction.auctionId(),100)).checked();
        bidder2.request("PLACE_BID",new PlaceBid(shortAuction.auctionId(),120)).checked();
        Wire outbid=null;
        long outbidDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(outbid==null&&System.nanoTime()<outbidDeadline) {
            Wire ev=bidder1Events.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"OUTBID".equals(ev.eventType())) outbid=ev;
        }
        assertNotNull(outbid,"Poprzedni lider powinien otrzymać zdarzenie OUTBID");
        assertEquals(120L,outbid.payload().path("amount").asLong());

        var byEnding=bidder1.request("LIST_AUCTIONS",Map.of("view","active","sort","ENDING_SOON")).checked().path("items");
        assertEquals(shortAuction.auctionId().toString(),byEnding.get(0).path("auctionId").asText());
        var byPrice=bidder1.request("LIST_AUCTIONS",Map.of("view","active","sort","HIGHEST_PRICE")).checked().path("items");
        assertEquals(longAuction.auctionId().toString(),byPrice.get(0).path("auctionId").asText());
        var bidding=bidder1.request("LIST_AUCTIONS",Map.of("view","bidding")).checked().path("items");
        assertEquals(1,bidding.size());
        assertEquals("BAD_REQUEST",bidder1.request("LIST_AUCTIONS",Map.of("view","active","sort","INVALID")).error().code());

        var stats1=bidder1.request("GET_USER_STATS",Map.of()).checked();
        assertEquals(0L,stats1.path("activeLeading").asLong());
        assertEquals(1L,stats1.path("activeOutbid").asLong());
        assertEquals(1L,stats1.path("totalBids").asLong());

        assertEquals("FORBIDDEN",bidder1.request("LIST_AUCTIONS",Map.of("view","admin_all")).error().code());
        assertEquals("FORBIDDEN",bidder1.request("ADMIN_GET_AUDIT",Map.of()).error().code());
        RpcConnection admin=connect();admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        assertTrue(admin.request("LIST_AUCTIONS",Map.of("view","admin_all")).checked().path("items").size()>=2);
        assertTrue(admin.request("ADMIN_GET_AUDIT",Map.of("source","AUCTION")).checked().path("items").size()>=2);

        advance(95);
        eventually(()->{try{return get(owner,shortAuction.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        var wonBy2=bidder2.request("LIST_AUCTIONS",Map.of("view","won")).checked().path("items");
        assertEquals(1,wonBy2.size());
        assertEquals(shortAuction.auctionId().toString(),wonBy2.get(0).path("auctionId").asText());
        assertEquals(0,bidder1.request("LIST_AUCTIONS",Map.of("view","won")).checked().path("items").size());
        var outcomeBeforeAck=owner.request("GET_AUCTION_OUTCOME",Map.of("auctionId",shortAuction.auctionId())).checked();
        assertEquals(2L,outcomeBeforeAck.path("uniqueBidders").asLong());
        assertTrue(outcomeBeforeAck.path("winnerAcknowledgedAt").isNull());
        assertEquals(1,bidder2.request("LIST_AUCTIONS",Map.of("view","won_unacked")).checked().path("items").size());
        assertEquals(0,bidder2.request("LIST_AUCTIONS",Map.of("view","won_acked")).checked().path("items").size());
        assertEquals("BAD_REQUEST",bidder2.request("LIST_AUCTIONS",Map.of("view","nonexistent")).error().code());
        bidder2.request("ACK_WIN_NOTICE",Map.of("auctionId",shortAuction.auctionId())).checked();
        var outcomeAfterAck=owner.request("GET_AUCTION_OUTCOME",Map.of("auctionId",shortAuction.auctionId())).checked();
        assertFalse(outcomeAfterAck.path("winnerAcknowledgedAt").isNull());
        assertEquals(0,bidder2.request("LIST_AUCTIONS",Map.of("view","won_unacked")).checked().path("items").size());
        assertEquals(1,bidder2.request("LIST_AUCTIONS",Map.of("view","won_acked")).checked().path("items").size());
    }

    @Test void adminCanSimulateConcurrentBidRaceSafely() throws Exception {
        RpcConnection owner=user("owner"),admin=connect();
        admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        Auction a=published(owner);
        assertEquals("FORBIDDEN",owner.request("ADMIN_SIMULATE_RACE",Map.of("auctionId",a.auctionId())).error().code());

        var race=admin.request("ADMIN_SIMULATE_RACE",Map.of("auctionId",a.auctionId())).checked();
        assertEquals(1L,race.path("acceptedCount").asLong());
        assertEquals(1L,race.path("rejectedCount").asLong());
        assertEquals(100L,race.path("contestedAmount").asLong());
        assertEquals(2,race.path("threads").size());
        var codes=race.path("threads").valueStream().map(t->t.path("code").asText()).toList();
        assertTrue(codes.contains("ACCEPTED"));
        assertTrue(codes.contains("BID_TOO_LOW"));
        Auction after=get(owner,a.auctionId());
        assertEquals(1L,after.bidCount());
        assertEquals(100L,after.currentPrice());

        advance(100);
        eventually(()->{try{return get(owner,a.auctionId()).status()==Status.FINISHED;}catch(Exception e){return false;}});
        assertEquals("AUCTION_NOT_ACTIVE",admin.request("ADMIN_SIMULATE_RACE",Map.of("auctionId",a.auctionId())).error().code());
    }

    @Test void logoutAndIdleExpiryInvalidateTokens() throws Exception {
        RpcConnection first=user("bidder"),other=connect();String token=first.request("LOGIN",new Credentials("bidder",password)).checked().path("token").asText();
        other.request("SESSION_RESUME",Map.of("token",token)).checked();first.request("LOGOUT",Map.of()).checked();assertEquals("SESSION_EXPIRED",other.request("LIST_AUCTIONS",Map.of()).error().code());
        token=first.request("LOGIN",new Credentials("bidder",password)).checked().path("token").asText();advance(1801);
        assertEquals("SESSION_EXPIRED",other.request("SESSION_RESUME",Map.of("token",token)).error().code());
    }

    @Test void globalAndAuctionChatPersistAndBroadcastWithEmojis() throws Exception {
        RpcConnection alice=user("chat_alice");
        BlockingQueue<Wire> bobEvents=new LinkedBlockingQueue<>();
        RpcConnection bob=new RpcConnection("127.0.0.1",server.port(),false,bobEvents::add);sockets.add(bob);
        bob.request("HELLO",Map.of()).checked();
        bob.request("REGISTER",new Registration("chat_bob","Bob Czat",password)).checked();
        bob.request("LOGIN",new Credentials("chat_bob",password)).checked();

        assertEquals("VALIDATION_ERROR",alice.request("SEND_CHAT",Map.of("body","   ")).error().code());

        String globalText="Cześć wszystkim! 🔥🎉";
        ChatMessage sentGlobal=Json.read(alice.request("SEND_CHAT",Map.of("body",globalText)).checked(),ChatMessage.class);
        assertNull(sentGlobal.auctionId());
        assertEquals(globalText,sentGlobal.body());

        Wire globalPush=null;
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(globalPush==null&&System.nanoTime()<deadline) {
            Wire ev=bobEvents.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"CHAT_MESSAGE".equals(ev.eventType())&&ev.payload().path("auctionId").isNull()) globalPush=ev;
        }
        assertNotNull(globalPush,"Zalogowany użytkownik powinien otrzymać globalną wiadomość czatu");
        assertEquals(globalText,globalPush.payload().path("body").asText());

        var globalHistory=bob.request("GET_CHAT",Map.of("limit",50)).checked().path("items");
        assertEquals(1,globalHistory.size());
        assertEquals(globalText,globalHistory.get(0).path("body").asText());

        Auction hiddenDraft=draft(alice);
        assertEquals("NOT_FOUND",bob.request("SEND_CHAT",Map.of("auctionId",hiddenDraft.auctionId(),"body","Hej")).error().code());
        assertEquals("NOT_FOUND",bob.request("GET_CHAT",Map.of("auctionId",hiddenDraft.auctionId())).error().code());

        Auction live=published(alice);
        bob.request("SUBSCRIBE_AUCTION",Map.of("auctionId",live.auctionId())).checked();

        String auctionText="Zapraszam do licytacji 💰⚡";
        ChatMessage sentAuction=Json.read(alice.request("SEND_CHAT",Map.of("auctionId",live.auctionId(),"body",auctionText)).checked(),ChatMessage.class);
        assertEquals(live.auctionId(),sentAuction.auctionId());
        assertEquals(auctionText,sentAuction.body());

        Wire auctionPush=null;
        long auctionDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(auctionPush==null&&System.nanoTime()<auctionDeadline) {
            Wire ev=bobEvents.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"CHAT_MESSAGE".equals(ev.eventType())&&live.auctionId().toString().equals(ev.payload().path("auctionId").asText())) auctionPush=ev;
        }
        assertNotNull(auctionPush,"Obserwator aukcji powinien otrzymać wiadomość z czatu aukcji");
        assertEquals(auctionText,auctionPush.payload().path("body").asText());

        var auctionHistory=bob.request("GET_CHAT",Map.of("auctionId",live.auctionId(),"limit",50)).checked().path("items");
        assertEquals(1,auctionHistory.size());
        assertEquals(auctionText,auctionHistory.get(0).path("body").asText());
        assertEquals(1,bob.request("GET_CHAT",Map.of("limit",50)).checked().path("items").size());

        BlockingQueue<Wire> charlieEvents=new LinkedBlockingQueue<>();
        RpcConnection charlie=new RpcConnection("127.0.0.1",server.port(),false,charlieEvents::add);sockets.add(charlie);
        charlie.request("HELLO",Map.of()).checked();
        charlie.request("REGISTER",new Registration("chat_charlie","Charlie Obserwator",password)).checked();
        charlie.request("LOGIN",new Credentials("chat_charlie",password)).checked();

        var peers=alice.request("LIST_CHAT_PEERS",Map.of()).checked().path("items");
        List<ChatPeer> peerList=new ArrayList<>();
        for(JsonNode n:peers) peerList.add(Json.read(n,ChatPeer.class));
        assertTrue(peerList.stream().noneMatch(p->"chat_alice".equals(p.login())),"Lista rozmówców nie powinna zawierać samego siebie");
        ChatPeer bobPeer=peerList.stream().filter(p->"chat_bob".equals(p.login())).findFirst().orElseThrow();
        assertTrue(bobPeer.online(),"Zalogowany Bob powinien być widoczny jako online");

        Long aliceId=Json.read(bob.request("LIST_CHAT_PEERS",Map.of()).checked().path("items").valueStream()
            .filter(n->"chat_alice".equals(n.path("login").asText())).findFirst().orElseThrow(),ChatPeer.class).id();
        assertEquals("VALIDATION_ERROR",alice.request("SEND_CHAT",Map.of("recipientId",aliceId,"body","Do siebie")).error().code());
        assertEquals("BAD_REQUEST",alice.request("SEND_CHAT",Map.of("auctionId",live.auctionId(),"recipientId",bobPeer.id(),"body","Konflikt")).error().code());

        String dmText="Hej Bob prywatnie! 💬💖";
        ChatMessage sentDm=Json.read(alice.request("SEND_CHAT",Map.of("recipientId",bobPeer.id(),"body",dmText)).checked(),ChatMessage.class);
        assertNull(sentDm.auctionId());
        assertEquals(bobPeer.id(),sentDm.recipientId());
        assertEquals(dmText,sentDm.body());

        Wire bobDmPush=null;
        long dmDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(bobDmPush==null&&System.nanoTime()<dmDeadline) {
            Wire ev=bobEvents.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"CHAT_MESSAGE".equals(ev.eventType())&&bobPeer.id().equals(ev.payload().path("recipientId").asLong())) bobDmPush=ev;
        }
        assertNotNull(bobDmPush,"Odbiorca powinien otrzymać prywatną wiadomość w czasie rzeczywistym");
        assertEquals(dmText,bobDmPush.payload().path("body").asText());
        assertNull(charlieEvents.poll(350,TimeUnit.MILLISECONDS),"Osoba trzecia nie może otrzymać cudzej wiadomości prywatnej");

        var dmHistoryBob=bob.request("GET_CHAT",Map.of("peerId",aliceId,"limit",50)).checked().path("items");
        assertEquals(1,dmHistoryBob.size());
        assertEquals(dmText,dmHistoryBob.get(0).path("body").asText());
        assertEquals(0,charlie.request("GET_CHAT",Map.of("peerId",aliceId,"limit",50)).checked().path("items").size());
        assertEquals(1,bob.request("GET_CHAT",Map.of("limit",50)).checked().path("items").size());

        assertEquals("FORBIDDEN",bob.request("ADMIN_GET_CHAT_LOGS",Map.of()).error().code());
        BlockingQueue<Wire> adminChatEvents=new LinkedBlockingQueue<>();
        RpcConnection admin=new RpcConnection("127.0.0.1",server.port(),false,adminChatEvents::add);sockets.add(admin);
        admin.request("HELLO",Map.of()).checked();
        admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        adminChatEvents.clear();

        alice.request("SEND_CHAT",Map.of("body","Wiadomość do moderacji")).checked();
        boolean gotChatLogPush=false;
        long chatPushDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!gotChatLogPush&&System.nanoTime()<chatPushDeadline) {
            Wire ev=adminChatEvents.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"ADMIN_CHAT_LOG_UPDATED".equals(ev.eventType())) gotChatLogPush=true;
        }
        assertTrue(gotChatLogPush,"Administrator powinien otrzymać ADMIN_CHAT_LOG_UPDATED na żywo");

        var allChatLogs=admin.request("ADMIN_GET_CHAT_LOGS",Map.of("pageSize",20)).checked().path("items");
        assertEquals(4,allChatLogs.size());
        var directLogs=admin.request("ADMIN_GET_CHAT_LOGS",Map.of("scope","DIRECT","query","prywatnie")).checked().path("items");
        assertEquals(1,directLogs.size());
        assertEquals("chat_alice",directLogs.get(0).path("senderLogin").asText());
        assertTrue(directLogs.get(0).path("senderEnabled").asBoolean());

        admin.request("ADMIN_SET_USER_STATUS",new UserStatus(aliceId,false,"Spam na czacie")).checked();
        var afterBan=admin.request("ADMIN_GET_CHAT_LOGS",Map.of("user","chat_alice","pageSize",5)).checked().path("items");
        assertFalse(afterBan.get(0).path("senderEnabled").asBoolean(),"Logi czatu powinny pokazywać zablokowany status nadawcy");
    }

    @Test void adminLogsEnrichUserContextSupportSearchAndPushLiveUpdates() throws Exception {
        BlockingQueue<Wire> adminEvents=new LinkedBlockingQueue<>();
        RpcConnection admin=new RpcConnection("127.0.0.1",server.port(),false,adminEvents::add);sockets.add(admin);
        admin.request("HELLO",Map.of()).checked();
        admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        adminEvents.clear();

        RpcConnection bad=connect();
        assertEquals("INVALID_CREDENTIALS",bad.request("LOGIN",new Credentials("nieistniejacy_user","zlehaslo123456")).error().code());
        RpcConnection marcin=user("log_marcin");
        Auction a=published(marcin);
        assertNotNull(a.auctionId());

        boolean gotPush=false;
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(!gotPush&&System.nanoTime()<deadline) {
            Wire ev=adminEvents.poll(200,TimeUnit.MILLISECONDS);
            if(ev!=null&&"ADMIN_LOG_UPDATED".equals(ev.eventType())) gotPush=true;
        }
        assertTrue(gotPush,"Administrator powinien otrzymać zdarzenie ADMIN_LOG_UPDATED w czasie rzeczywistym");

        eventually(()->{
            try {
                var byUser=admin.request("ADMIN_GET_LOGS",Map.of("userId","log_marcin","pageSize",20)).checked().path("items");
                boolean hasLogin=byUser.valueStream().anyMatch(n->"LOGIN".equals(n.path("eventType").asText())
                    &&"log_marcin".equals(n.path("userLogin").asText())
                    &&n.path("message").asText().contains("@log_marcin"));
                boolean hasPublish=byUser.valueStream().anyMatch(n->"AUCTION_PUBLISHED".equals(n.path("eventType").asText())
                    &&n.path("auctionNumber").asLong()==a.auctionNumber());
                var failed=admin.request("ADMIN_GET_LOGS",Map.of("level","WARN","query","nieistniejacy_user","pageSize",10)).checked().path("items");
                boolean hasFailed=failed.valueStream().anyMatch(n->"LOGIN_FAILED".equals(n.path("eventType").asText()));
                return hasLogin&&hasPublish&&hasFailed;
            } catch(Exception e) { return false; }
        });
    }

    @Test void securityHardeningBlocksNulDosControlCharsLikeWildcardsSlotAbuseAndDemoDms() throws Exception {
        // 1. NUL byte in unauthenticated or authenticated payloads must be rejected cleanly without fail-stopping the server.
        RpcConnection anon=connect();
        assertEquals("BAD_REQUEST",anon.request("REGISTER",new Registration("nul_user","Bad\u0000Name",password)).error().code());
        assertEquals("BAD_REQUEST",anon.request("LOGIN",new Credentials("nul\u0000login",password)).error().code());
        assertTrue(server.isHealthy(),"NUL byte in request must never trigger server fail-stop");

        RpcConnection owner=user("sec_owner"),admin=connect();
        admin.request("LOGIN",new Credentials("admin_test",password)).checked();
        assertEquals("BAD_REQUEST",owner.request("LIST_AUCTIONS",Map.of("view","active","query","a\u0000b")).error().code());
        assertEquals("BAD_REQUEST",owner.request("SEND_CHAT",Map.of("body","hej\u0000swiecie")).error().code());
        assertTrue(server.isHealthy());

        // 2. Single-line control chars / ANSI / Unicode Bidi overrides rejected; chat sanitizes them cleanly.
        assertEquals("VALIDATION_ERROR",anon.request("REGISTER",new Registration("ctrl_user","Line1\nLine2",password)).error().code());
        assertEquals("VALIDATION_ERROR",anon.request("REGISTER",new Registration("bidi_user","Safe\u202EAdmin",password)).error().code());
        assertEquals("VALIDATION_ERROR",owner.request("CREATE_DRAFT",new Draft(null,0,"Tytuł\u001B[31m","Opis","OTHER",100,10,null,90)).error().code());

        ChatMessage cleaned=Json.read(owner.request("SEND_CHAT",Map.of("body","Cześć\u001B\u202E 🔥")).checked(),ChatMessage.class);
        assertEquals("Cześć 🔥",cleaned.body());

        // 3. SQL LIKE wildcards (%) must match literally in catalog and user search.
        Auction live=published(owner);
        assertEquals(0,owner.request("LIST_AUCTIONS",Map.of("view","active","query","%")).checked().path("items").size());
        assertEquals(0,admin.request("ADMIN_LIST_USERS",Map.of("query","%")).checked().path("items").size());

        // 4. Per-user concurrent photo upload cap (max 2) + immediate slot release on PHOTO_FINISH without PHOTO_ABORT.
        Auction d1=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Foto 1","","OTHER",100,10,null,90)).checked(),Auction.class);
        Auction d2=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Foto 2","","OTHER",100,10,null,90)).checked(),Auction.class);
        Auction d3=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,"Foto 3","","OTHER",100,10,null,90)).checked(),Auction.class);
        byte[] img=image();String sha=pl.edu.bidroom.server.service.PhotoService.sha(img);
        String up1=owner.request("PHOTO_BEGIN",Map.of("auctionId",d1.auctionId(),"expectedVersion",d1.version(),"bytes",img.length,"sha256",sha)).checked().path("uploadId").asText();
        String up2=owner.request("PHOTO_BEGIN",Map.of("auctionId",d2.auctionId(),"expectedVersion",d2.version(),"bytes",img.length,"sha256",sha)).checked().path("uploadId").asText();
        assertEquals("CAPACITY_REACHED",owner.request("PHOTO_BEGIN",Map.of("auctionId",d3.auctionId(),"expectedVersion",d3.version(),"bytes",img.length,"sha256",sha)).error().code());
        owner.request("PHOTO_CHUNK",Map.of("uploadId",up1,"offset",0,"base64",Base64.getEncoder().encodeToString(img))).checked();
        owner.request("PHOTO_FINISH",Map.of("uploadId",up1)).checked(); // Without calling PHOTO_ABORT!
        String up3=owner.request("PHOTO_BEGIN",Map.of("auctionId",d3.auctionId(),"expectedVersion",d3.version(),"bytes",img.length,"sha256",sha)).checked().path("uploadId").asText();
        owner.request("PHOTO_ABORT",Map.of("uploadId",up2)).checked();
        owner.request("PHOTO_ABORT",Map.of("uploadId",up3)).checked();

        // 5. System demo_seller account is hidden from chat peers and rejects DMs.
        Long botId=Json.read(admin.request("ADMIN_CREATE_USER",new NewUser("bot_demo","Bot Systemowy",password,"USER")).checked(),User.class).id();
        server.database().transaction(c->{
            Sql.update(c,"UPDATE app_user SET demo_seller=true WHERE id=?",botId);
            return null;
        });
        var peers=owner.request("LIST_CHAT_PEERS",Map.of()).checked().path("items");
        assertTrue(peers.valueStream().noneMatch(n->"bot_demo".equals(n.path("login").asText())));
        assertEquals("FORBIDDEN",owner.request("SEND_CHAT",Map.of("recipientId",botId,"body","Hej bot")).error().code());
        assertEquals("FORBIDDEN",owner.request("GET_CHAT",Map.of("peerId",botId)).error().code());

        // 6. LOG_BATCH rejects invalid eventType and rate-limits flooding.
        var badEntry=new DurableLog.Entry(UUID.randomUUID(),UUID.randomUUID(),clock.instant(),"INFO","BAD TYPE!",live.auctionId(),null,"ok");
        assertEquals("BAD_REQUEST",owner.request("LOG_BATCH",Map.of("entries",List.of(badEntry))).error().code());
        List<DurableLog.Entry> fifty=new ArrayList<>();
        for(int i=0;i<50;i++) fifty.add(new DurableLog.Entry(UUID.randomUUID(),UUID.randomUUID(),clock.instant(),"INFO","FLOOD_TEST",null,null,"msg "+i));
        for(int b=0;b<2;b++) owner.request("LOG_BATCH",Map.of("entries",fifty)).checked();
        assertEquals("RATE_LIMITED",owner.request("LOG_BATCH",Map.of("entries",fifty)).error().code());

        // 7. SESSION_RESUME is rate-limited against brute-force token probing.
        RpcConnection probe=connect();
        boolean limited=false;
        for(int i=0;i<65;i++) {
            Wire res=probe.request("SESSION_RESUME",Map.of("token","invalid-token-"+i));
            assertFalse(res.ok());
            if("RATE_LIMITED".equals(res.error().code())) { limited=true;break; }
        }
        assertTrue(limited,"SESSION_RESUME musi podlegać ograniczeniu liczby prób (RateLimiter)");
    }
}

