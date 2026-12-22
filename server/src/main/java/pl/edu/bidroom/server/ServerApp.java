package pl.edu.bidroom.server;

import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.ChatMessage;
import pl.edu.bidroom.server.persistence.*;
import pl.edu.bidroom.server.service.*;
import pl.edu.bidroom.server.transport.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ServerApp implements AutoCloseable {
    private final ServerConfig config;private final Clock clock;
    private Database db;private Connection guard;private AuctionService auctions;private AuthService auth;private LogService logs;private ReportService reports;private PhotoService photos;private ChatService chat;private final TaskRegistry tasks=new TaskRegistry();private final long started=System.nanoTime();
    private ServerSocket listener;private DatagramSocket discoverySocket;private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    private final Set<ClientSessionHandler> clients=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String,java.util.concurrent.atomic.AtomicInteger> connectionsPerIp=new ConcurrentHashMap<>();
    private final Semaphore clientSlots;private final Semaphore bytes=new Semaphore(16*1024*1024);
    private final AtomicBoolean closed=new AtomicBoolean();private volatile boolean healthy=true;
    private final java.util.concurrent.atomic.AtomicLong lastAdminLogPush=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastAdminChatLogPush=new java.util.concurrent.atomic.AtomicLong();
    public ServerApp(ServerConfig config,Clock clock) throws Exception {
        this.config=config;this.clock=clock;config.validate();clientSlots=new Semaphore(config.maxClients());
        try {
            Files.createDirectories(config.dataDir());
            db=new Database(config);
            Properties credentials=new Properties();credentials.setProperty("user",config.dbUser());credentials.setProperty("password",config.dbPassword());credentials.setProperty("connectTimeout","3");credentials.setProperty("socketTimeout","3");
            guard=DriverManager.getConnection(config.dbUrl(),credentials);
            boolean acquired=Boolean.TRUE.equals(Sql.one(guard,"SELECT pg_try_advisory_lock(710000)",r->r.getBoolean(1)));
            if(!acquired)throw new IllegalStateException("Dla tej bazy działa już serwer BidRoom.");
            auth=new AuthService(db,clock);auth.bootstrap(config.adminLogin(),config.adminPassword(),config.profile().equals("local"));
            CommandService commands=new CommandService(clock,config.hmacSecret());
            auctions=new AuctionService(db,auth,commands,clock,config.maxAuctions(),tasks);auctions.onFailure(this::unavailable);
            logs=new LogService(db,config.dataDir(),tasks,clock);logs.onSaved(this::notifyAdminLogs);tasks.onEvent(logs::record);reports=new ReportService(db,auctions.repository(),config.dataDir(),clock,logs,tasks);photos=new PhotoService(db,auth,auctions,commands,clock);
            chat=new ChatService(db,auth,auctions.repository(),clock);chat.onMessage(this::broadcastChat);
            auctions.onSnapshot(this::broadcast);
            auctions.onOutbid(this::notifyOutbid);
            auth.onRevoke(id->{ reports.clear(id);photos.clear(id);for(ClientSessionHandler client:clients)if(id.equals(client.userId)) { var subs=List.copyOf(client.subscriptions);client.send(Wire.event("SESSION_REVOKED",clock.instant(),Map.of()));client.close();subs.forEach(this::notifyWatchers); } });
            auctions.recover();
            listener=createListener();listener.bind(new InetSocketAddress(config.host(),config.port()),config.maxClients());
            if (config.demoAuctions()) {
                int published = DemoAuctions.populate(auth,auctions,clock);
                if (published>0) logs.record("DEMO_AUCTIONS_STARTED","Opublikowano aukcje demonstracyjne: "+published+".");
            }
            Dispatcher dispatcher=new Dispatcher(db,auth,auctions,commands,logs,reports,photos,chat,clock,config,this::metrics,this::notifyWatchers,this::onlineUserIds);
            executor.submit(tasks.track("ACCEPTOR","TCP",()->accept(dispatcher)));executor.submit(tasks.track("MONITOR","stan serwera",this::monitor));
            startLanDiscoveryIfEnabled();
            logs.record("SERVER_STARTED","Uruchomiono serwer i odtworzono aukcje.");
        } catch(Exception e) { close();throw e; }
    }
    private ServerSocket createListener() throws Exception {
        if(!config.tls())return new ServerSocket();
        KeyStore store=KeyStore.getInstance("PKCS12");char[] password=config.keyPassword().toCharArray();
        try(InputStream in=Files.newInputStream(Path.of(config.keyStore()))) { store.load(in,password); }
        KeyManagerFactory manager=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());manager.init(store,password);Arrays.fill(password,'\0');
        SSLContext context=SSLContext.getInstance("TLS");context.init(manager.getKeyManagers(),null,null);
        SSLServerSocket socket=(SSLServerSocket)context.getServerSocketFactory().createServerSocket();socket.setEnabledProtocols(new String[]{"TLSv1.3","TLSv1.2"});return socket;
    }
    private void startLanDiscoveryIfEnabled() {
        try {
            if (!config.profile().equals("local") || config.tls() || InetAddress.getByName(config.host()).isLoopbackAddress()) return;
            DatagramSocket socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(LanDiscovery.DISCOVERY_PORT));
            discoverySocket = socket;
            executor.submit(tasks.track("DISCOVERY", "LAN UDP", () -> serveDiscovery(socket)));
        } catch (IOException e) {
            if (logs != null) logs.record("LAN_DISCOVERY_UNAVAILABLE", "Pominięto wykrywanie LAN UDP: " + e.getMessage());
        }
    }
    private Void serveDiscovery(DatagramSocket socket) {
        byte[] buffer = new byte[256];
        byte[] replyBytes = (LanDiscovery.RESPONSE_PREFIX + port()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        long windowSecond = 0;
        int repliesInWindow = 0;
        while (isHealthy() && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String text = new String(packet.getData(), packet.getOffset(), packet.getLength(), java.nio.charset.StandardCharsets.UTF_8).strip();
                if (LanDiscovery.REQUEST.equals(text) && LanDiscovery.isPrivateOrLocalClientTarget(packet.getAddress())) {
                    long sec = System.nanoTime() / 1_000_000_000L;
                    if (sec != windowSecond) { windowSecond = sec; repliesInWindow = 0; }
                    if (++repliesInWindow <= 30) {
                        socket.send(new DatagramPacket(replyBytes, replyBytes.length, packet.getAddress(), packet.getPort()));
                    }
                }
            } catch (IOException e) {
                if (closed.get() || socket.isClosed()) break;
            }
        }
        return null;
    }
    private Void accept(Dispatcher dispatcher) {
        int maxPerRemoteIp=Math.max(6,config.maxClients()/2);
        while(isHealthy()) {
            try {
                Socket socket=listener.accept();
                if(!clientSlots.tryAcquire()) { socket.close();continue; }
                InetAddress remoteAddr=socket.getInetAddress();
                String ipKey=remoteAddr==null?"unknown":remoteAddr.getHostAddress();
                boolean enforcePerIp=remoteAddr!=null&&!remoteAddr.isLoopbackAddress();
                if(enforcePerIp&&!tryAcquireIpSlot(ipKey,maxPerRemoteIp)) {
                    clientSlots.release();
                    try { socket.close(); } catch(IOException ignored) { }
                    logs.record("WARN","CONNECTION_RATE_LIMITED",null,null,"Odrzucono nadmiarowe połączenie TCP z "+ipKey+" (limit na IP: "+maxPerRemoteIp+")");
                    continue;
                }
                ClientSessionHandler client=new ClientSessionHandler(socket,dispatcher,executor,bytes,c->{
                    var subs=List.copyOf(c.subscriptions);c.subscriptions.clear();
                    clients.remove(c);
                    if(enforcePerIp) releaseIpSlot(ipKey);
                    clientSlots.release();
                    subs.forEach(this::notifyWatchers);
                    String who=c.userId!=null?c.userDisplayName+" (@"+c.userLogin+", #"+c.userId+") z "+c.address():"niezalogowany klient z "+c.address();
                    logs.record("INFO","CLIENT_DISCONNECTED",c.userId,null,"Rozłączono: "+who);
                },this::unavailable,tasks);
                clients.add(client);
                try { executor.submit(tasks.track("CLIENT","połączenie",client));logs.record("INFO","CLIENT_CONNECTED",null,null,"Nowe połączenie TCP z "+client.address()); }
                catch(RejectedExecutionException e) { client.close();clients.remove(client);if(enforcePerIp) releaseIpSlot(ipKey);clientSlots.release(); }
            } catch(IOException e) { if(!closed.get())unavailable(e);break; }
        }
        return null;
    }
    private boolean tryAcquireIpSlot(String ip,int limit) {
        if(connectionsPerIp.size()>2048&&!connectionsPerIp.containsKey(ip)) return false;
        var counter=connectionsPerIp.computeIfAbsent(ip,k->new java.util.concurrent.atomic.AtomicInteger());
        if(counter.incrementAndGet()>limit) {
            releaseIpSlot(ip);
            return false;
        }
        return true;
    }
    private void releaseIpSlot(String ip) {
        connectionsPerIp.computeIfPresent(ip,(k,v)->v.decrementAndGet()<=0?null:v);
    }
    private Void monitor() {
        try {
            while(isHealthy()) {
                TimeUnit.SECONDS.sleep(1);
                if(!guard.isValid(2)) { unavailable(new SQLException("Utrata blokady instancji"));break; }
                clients.forEach(ClientSessionHandler::checkProgress);auth.sweep();reports.sweep();photos.sweep();
                String metricsFile=System.getProperty("bidroom.metricsFile");
                if(metricsFile!=null) {
                    var sample=Map.of("time",clock.instant().toString(),"clients",clients.size(),"liveAuctions",auctions.liveCount(),"auctionContexts",auctions.runtimes().size(),"activeDatabaseConnections",db.activeConnections());
                    try { Files.writeString(Path.of(metricsFile),Json.node(sample)+System.lineSeparator(),StandardOpenOption.CREATE,StandardOpenOption.APPEND); }
                    catch(IOException e) { logs.record("METRICS_WRITE_FAILED","Nie zapisano próbki pomiarowej."); }
                }
            }
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        catch(Exception e) { unavailable(e); }
        return null;
    }
    private void unavailable(Exception failure) {
        healthy=false;
        if(logs!=null)logs.record("STORAGE_UNAVAILABLE","Wstrzymano pracę; wymagane ponowne uzgodnienie stanu bazy.");
        try { if(discoverySocket!=null)discoverySocket.close(); }catch(Exception ignored) { }
        try { if(listener!=null)listener.close(); }catch(IOException ignored) { }
        clients.forEach(ClientSessionHandler::close);
        if(auctions!=null)auctions.close();
    }
    private void broadcast(Auction auction) {
        for(ClientSessionHandler client:clients) {
            if(client.userId==null)continue;
            // Private drafts are never broadcast, even before subscription authorization finishes.
            if(auction.publishedAt()==null)continue;
            client.send(Wire.event("CATALOG_INVALIDATED",clock.instant(),Map.of()));
            if (Objects.equals(client.userId,auction.winnerId()))
                client.send(Wire.event("WIN_AVAILABLE",clock.instant(),Map.of()));
            if (auction.status()==Models.Status.FINISHED && Objects.equals(client.userId,auction.ownerId())) {
                var ended=new LinkedHashMap<String,Object>();
                ended.put("auctionId",auction.auctionId());ended.put("auctionNumber",auction.auctionNumber());
                ended.put("title",auction.title());ended.put("bidCount",auction.bidCount());
                ended.put("finalPrice",auction.currentPrice());ended.put("winnerName",auction.leaderName());
                client.send(Wire.event("OWNER_AUCTION_ENDED",clock.instant(),ended));
            }
            if(client.subscriptions.contains(auction.auctionId()))client.send(Wire.event("AUCTION_SNAPSHOT",clock.instant(),auction));
        }
    }
    private void notifyAdminLogs() {
        long now=System.nanoTime();
        long prev=lastAdminLogPush.get();
        if(now-prev<TimeUnit.MILLISECONDS.toNanos(300)) return;
        if(!lastAdminLogPush.compareAndSet(prev,now)) return;
        Wire event=Wire.event("ADMIN_LOG_UPDATED",clock.instant(),Map.of());
        for(ClientSessionHandler client:clients) {
            if(client.userId!=null&&client.admin) client.send(event);
        }
    }
    private Set<Long> onlineUserIds() {
        Set<Long> ids=new HashSet<>();
        for(ClientSessionHandler client:clients) {
            if(client.userId!=null) ids.add(client.userId);
        }
        return ids;
    }
    private void broadcastChat(ChatMessage message) {
        Wire event=Wire.event("CHAT_MESSAGE",clock.instant(),message);
        boolean pushAdminLog=false;
        long now=System.nanoTime();
        long prev=lastAdminChatLogPush.get();
        if(now-prev>=TimeUnit.MILLISECONDS.toNanos(300)&&lastAdminChatLogPush.compareAndSet(prev,now)) {
            pushAdminLog=true;
        }
        Wire adminEvent=pushAdminLog?Wire.event("ADMIN_CHAT_LOG_UPDATED",clock.instant(),Map.of()):null;
        for(ClientSessionHandler client:clients) {
            if(client.userId==null)continue;
            if(message.auctionId()!=null) {
                if(client.subscriptions.contains(message.auctionId())) client.send(event);
            } else if(message.recipientId()!=null) {
                if(client.userId.equals(message.senderId())||client.userId.equals(message.recipientId())) client.send(event);
            } else {
                client.send(event);
            }
            if(adminEvent!=null&&client.admin) client.send(adminEvent);
        }
    }
    private void notifyOutbid(Long previousLeaderId,Auction auction) {
        if(previousLeaderId==null||auction.currentPrice()==null)return;
        var payload=Map.of("auctionId",auction.auctionId(),"auctionNumber",auction.auctionNumber(),"title",auction.title(),"amount",auction.currentPrice(),"leaderName",auction.leaderName()==null?"":auction.leaderName());
        for(ClientSessionHandler client:clients) {
            if(Objects.equals(client.userId,previousLeaderId)) client.send(Wire.event("OUTBID",clock.instant(),payload));
        }
    }
    private void notifyWatchers(UUID auctionId) {
        long count=clients.stream().filter(c->c.userId!=null&&c.subscriptions.contains(auctionId)).count();
        var event=Wire.event("AUCTION_WATCHERS",clock.instant(),Map.of("auctionId",auctionId,"count",count));
        for(ClientSessionHandler client:clients) {
            if(client.userId!=null&&client.subscriptions.contains(auctionId)) client.send(event);
        }
    }
    public boolean isHealthy() { return healthy&&!closed.get(); }
    public int port() { return listener.getLocalPort(); }
    public Database database() { return db; }
    public AuctionService auctions() { return auctions; }
    public Object metrics() throws Exception {
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("uptimeSeconds",TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-started));result.put("clients",clients.size());result.put("maxClients",config.maxClients());
        result.put("liveAuctions",auctions.liveCount());result.put("maxAuctions",config.maxAuctions());result.put("auctionContexts",auctions.runtimes().size());result.put("tasks",tasks.snapshot());
        var memory=java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();result.put("heapUsedBytes",memory.getUsed());result.put("heapMaxBytes",memory.getMax());
        result.put("platformThreads",java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount());
        var operating=java.lang.management.ManagementFactory.getOperatingSystemMXBean();double cpu=operating instanceof com.sun.management.OperatingSystemMXBean os?os.getProcessCpuLoad():-1;
        result.put("cpuPercent",cpu<0?-1:Math.round(cpu*1000)/10.0);result.put("databaseActive",db.activeConnections());result.put("databasePoolMax",config.poolSize());
        result.put("counts",db.read(c->Sql.one(c,"SELECT (SELECT count(*) FROM app_user),(SELECT count(*) FROM auction),(SELECT count(*) FROM bid),(SELECT count(*) FROM auction_report),(SELECT count(*) FROM auction_photo),(SELECT count(*) FROM diagnostic_log)",r->Map.of("users",r.getLong(1),"auctions",r.getLong(2),"bids",r.getLong(3),"reports",r.getLong(4),"photos",r.getLong(5),"logs",r.getLong(6)))));
        result.put("reportsPath",config.dataDir().resolve("reports").toAbsolutePath().toString());result.put("tls",config.tls());return result;
    }
    public int clientCount() { return clients.size(); }
    @Override public void close() {
        if(!closed.compareAndSet(false,true))return;healthy=false;
        try { if(discoverySocket!=null)discoverySocket.close(); }catch(Exception ignored) { }
        try { if(listener!=null)listener.close(); }catch(IOException ignored) { }
        clients.forEach(ClientSessionHandler::close);if(auctions!=null)auctions.close();executor.shutdownNow();
        try { executor.awaitTermination(5,TimeUnit.SECONDS); }catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        if(reports!=null)reports.close();if(logs!=null) { logs.record("SERVER_STOPPED","Zatrzymano serwer.");logs.close(); }
        if(db!=null)db.close();try { if(guard!=null)guard.close(); }catch(SQLException ignored) { }
    }
}
