package pl.edu.bidroom.client;

import javafx.application.*;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.stage.*;
import pl.edu.bidroom.client.ui.MainController;
import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Explicit JavaFX UI verification; screenshots come from the rendered scene, never a mockup. */
public final class GuiSmoke {
    private GuiSmoke() { }
    public static void main(String[] args) { Application.launch(SmokeApplication.class,args); }
    public static final class SmokeApplication extends Application {
        private ClientGateway gateway;private MainController controller;private Scene scene;private Stage stage;
        private final ExecutorService worker=Executors.newVirtualThreadPerTaskExecutor();
        private String login,password;private UUID auction;private ClientConfig config;private Path output;
        @Override public void init() throws Exception {
            config=ClientConfig.load();output=Path.of(System.getProperty("bidroom.screenshots","docs/screenshots"));Files.createDirectories(output);
            login="gui_"+UUID.randomUUID().toString().substring(0,8);password=UUID.randomUUID().toString();gateway=new ClientGateway(config);
            waitUntil(gateway::online,20);
            gateway.register(login,"Alicja • pokaz",password);
            gateway.register(login+"_owner","Pracownia projektowa",password);
        }
        private UUID publishTestAuction() throws Exception {
            try(RpcConnection owner=connectOwner()) {
                return publishTestAuction(owner,"Torba PK · próba licytacji",60);
            }
        }
        private RpcConnection connectOwner() throws Exception {
            return connectAs(login+"_owner",password);
        }
        private RpcConnection connectAs(String login,String secret) throws Exception {
            RpcConnection owner=new RpcConnection(config.host(),config.port(),config.tls(),event->{});
            try {
                owner.request("HELLO",Map.of()).checked();owner.request("LOGIN",new Credentials(login,secret)).checked();
                return owner;
            } catch(Exception error) { owner.close();throw error; }
        }
        private UUID publishTestAuction(RpcConnection owner,String title,int duration) throws Exception {
            Auction draft=Json.read(owner.request("CREATE_DRAFT",new Draft(null,0,title,
                "Aukcja demonstracyjna w wirtualnych punktach.","ACCESSORIES",100,10,null,duration)).checked(),Auction.class);
            draft=PhotoTransfer.upload((op,p)->owner.request(op,p).checked(),draft,
                Files.readAllBytes(Path.of("server/src/main/resources/demo/pk-shop/bag.jpg")));
            return Json.read(owner.request("PUBLISH_AUCTION",new Publish(draft.auctionId(),draft.version())).checked(),Auction.class).auctionId();
        }
        @Override public void start(Stage stage) throws Exception {
            this.stage=stage;FXMLLoader loader=new FXMLLoader(getClass().getResource("/ui/main.fxml"));
            double scale=Double.parseDouble(System.getProperty("glass.win.uiScale","2.0"));boolean layoutOnly=Boolean.getBoolean("bidroom.layoutOnly");
            scene=new Scene(loader.load(),layoutOnly?1366/scale-20:1180,layoutOnly?768/scale-60:740);scene.getStylesheets().add(getClass().getResource("/ui/app.css").toExternalForm());controller=loader.getController();controller.initializeGateway(gateway,stage);stage.setTitle("BidRoom • weryfikacja GUI");stage.setScene(scene);stage.show();
            worker.submit((Callable<Void>)()->{try { scenario();System.out.println("GUI_SMOKE_PASSED"); }catch(Throwable e) { e.printStackTrace();System.setProperty("bidroom.gui.failed","true"); }finally { Platform.runLater(Platform::exit); }return null;});
        }
        private void scenario() throws Exception {
            if(!checkLabel("Piotr Grodny • Marcin Gurdziel • Oliwia Jarosz")||!checkLabel("2026/2027"))throw new AssertionError("Brak autorów lub roku na ekranie logowania");
            screenshot("01-logowanie.png");
            fx(()->{
                ((TextField)scene.lookup("#login")).setText(login);
                var masked=(PasswordField)scene.lookup("#password");masked.setText(password);
                var reveal=(ToggleButton)scene.lookup("#passwordReveal");reveal.fire();
                var plain=(TextField)scene.lookup("#passwordVisible");
                if(!plain.isVisible()||!plain.getText().equals(password)||masked.isVisible())throw new AssertionError("Oko nie ujawnia hasła w polu");
                reveal.fire();
                if(!masked.isVisible()||!masked.getText().equals(password)||plain.isVisible())throw new AssertionError("Oko nie przywraca maskowania");
                ((Button)scene.lookup("#loginSubmit")).fire();return null;
            });
            waitUntil(()->gateway.user()!=null,15);waitUntil(()->checkLabel("Aukcje na żywo"),10);
            waitUntil(()->checkLabel("Bluza z kapturem PK"),5);
            UUID hoodieId=UUID.fromString(gateway.request("LIST_AUCTIONS",Map.of("view","active")).path("items").valueStream()
                .filter(n -> n.path("title").asText().startsWith("Bluza")).findFirst().orElseThrow().path("auctionId").asText());
            waitUntil(()->nodeExists("#photo-"+hoodieId),10);
            fx(()->{
                Button pause=(Button)scene.lookup("#lookbookPause");
                pause.fire();
                Label position=(Label)scene.lookup("#lookbookPosition");
                String before=position.getText();
                ((Button)scene.lookup("#lookbookNext")).fire();
                if (before.equals(position.getText())) throw new AssertionError("Zdjęcie w kolekcji PK się nie zmieniło");
                ((Button)scene.lookup("#lookbookNext")).fire();
                return null;
            });
            screenshot("02-katalog.png");
            fx(()->{((Button)scene.lookup("#scheduledNav")).fire();return null;});
            waitUntil(()->checkLabel("Torba bawełniana"),8);
            UUID toteId=UUID.fromString(gateway.request("LIST_AUCTIONS",Map.of("view","scheduled")).path("items").valueStream()
                .filter(n -> n.path("title").asText().startsWith("Torba")).findFirst().orElseThrow().path("auctionId").asText());
            waitUntil(()->nodeExists("#photo-"+toteId),10);
            screenshot("02b-zaplanowane.png");
            fx(()->{
                Button openBtn=(Button)scene.lookup("#auction-"+toteId).lookup(".button");
                openBtn.requestFocus();
                openBtn.fire();
                return null;
            });
            waitUntil(()->nodeExists(".back-button"),10);
            TimeUnit.MILLISECONDS.sleep(150);
            fx(()->{
                Node activeNav=scene.lookup("#activeNav");
                Node scheduledNav=scene.lookup("#scheduledNav");
                long currentCount=scene.getRoot().lookupAll(".nav").stream()
                    .filter(n->n.getPseudoClassStates().stream().anyMatch(pc->"current".equals(pc.getPseudoClassName()))).count();
                if(currentCount!=1)throw new AssertionError("Powinna być zaznaczona dokładnie 1 zakładka, a jest: "+currentCount);
                if(activeNav.isFocused())throw new AssertionError("Zakładka Aukcje przejęła niepożądany fokus po otwarciu aukcji z Zaplanowanych");
                if(scheduledNav.getPseudoClassStates().stream().noneMatch(pc->"current".equals(pc.getPseudoClassName())))
                    throw new AssertionError("Zakładka Zaplanowane powinna pozostać zaznaczona");
                Button back=(Button)scene.getRoot().lookupAll(".back-button").stream().findFirst().orElseThrow();
                back.fire();
                return null;
            });
            waitUntil(()->nodeExists("#photo-"+toteId),10);
            double scrollYBefore=fx(()->scene.lookup("#scroll").localToScene(0,0).getY());
            double scrollWBefore=fx(()->((ScrollPane)scene.lookup("#scroll")).getViewportBounds().getWidth());
            fx(()->{((Button)scene.lookup("#arenaNav")).fire();return null;});
            waitUntil(()->nodeExists("#arenaGrid")&&arenaCardCount()>=2,10);
            TimeUnit.MILLISECONDS.sleep(250);
            double scrollYAfter=fx(()->scene.lookup("#scroll").localToScene(0,0).getY());
            double scrollWAfter=fx(()->((ScrollPane)scene.lookup("#scroll")).getViewportBounds().getWidth());
            if(Math.abs(scrollYAfter-scrollYBefore)>1.0)throw new AssertionError("Wejście do Areny przesunęło układ w pionie: "+scrollYBefore+" -> "+scrollYAfter);
            if(Math.abs(scrollWAfter-scrollWBefore)>1.0)throw new AssertionError("Wejście do Areny przesunęło szerokość widoku: "+scrollWBefore+" -> "+scrollWAfter);
            screenshot("02c-arena.png");
            fx(()->{((Button)scene.lookup("#chatNav")).fire();return null;});
            waitUntil(()->nodeExists("#chatPeerList")&&nodeExists("#globalChatPanel")&&nodeExists("#globalChatInput"),10);
            fx(()->{
                ((ToggleButton)scene.lookup("#globalChatEmoji")).fire();
                ((TextField)scene.lookup("#globalChatInput")).setText("Test czatu 🔥");
                ((Button)scene.lookup("#globalChatSend")).fire();
                return null;
            });
            waitUntil(()->checkLabel("Test czatu 🔥"),10);
            waitUntil(()->checkLabel("Pracownia projektowa"),10);
            fx(()->{
                Button peerBtn=(Button)scene.getRoot().lookupAll(".chat-peer-row").stream()
                    .filter(n->n instanceof Button b&&b.getId()!=null&&b.getId().startsWith("chatPeer-"))
                    .filter(n->n.lookupAll(".label").stream().anyMatch(l->l instanceof Label lb&&"Pracownia projektowa".equals(lb.getText())))
                    .findFirst().orElseThrow();
                peerBtn.fire();
                return null;
            });
            waitUntil(()->checkLabel("Czat prywatny · Pracownia projektowa"),10);
            fx(()->{
                ((TextField)scene.lookup("#globalChatInput")).setText("Cześć prywatnie 😊");
                ((Button)scene.lookup("#globalChatSend")).fire();
                return null;
            });
            waitUntil(()->checkLabel("Cześć prywatnie 😊"),10);
            TimeUnit.MILLISECONDS.sleep(200);
            screenshot("02d-czat.png");
            fx(()->{((Button)scene.lookup("#activeNav")).fire();return null;});
            auction = publishTestAuction();
            waitUntil(()->nodeExists("#auction-"+auction),10);
            fx(()->{Node card=scene.lookup("#auction-"+auction);((Button)card.lookup(".button")).fire();return null;});
            waitUntil(()->nodeExists("#bidSubmit")&&nodeExists("#auctionChatPanel"),10);TimeUnit.MILLISECONDS.sleep(300);screenshot("03-aukcja.png");
            if(Boolean.getBoolean("bidroom.layoutOnly")) {
                var layout=fx(()->Map.of("outputScale",stage.getOutputScaleX(),"sceneWidth",scene.getWidth(),"sceneHeight",scene.getHeight(),"physicalTarget","1366x768","bidButtonPresent",scene.lookup("#bidSubmit")!=null));
                if(System.getenv("BIDROOM_BOOTSTRAP_ADMIN_PASSWORD")!=null) {
                    loginAsAdmin();click("#adminNav");click("#adminCreate");
                    waitUntil(()->{try{return fx(()->currentDialog().lookup("#accountLogin")!=null);}catch(Exception e){return false;}},8);
                    Scene dialog=fx(()->currentDialog().getScene());
                    snapshot("09c-nowe-konto.png",dialog,false);
                    double dialogHeight=fx(()->dialog.getWindow().getHeight()*stage.getOutputScaleY());
                    if(dialogHeight>=768)throw new AssertionError("Formularz konta wykracza poza wysokość ekranu: "+dialogHeight+" px");
                    fx(()->{
                        DialogPane pane=currentDialog();
                        ButtonType cancel=pane.getButtonTypes().stream().filter(b->b.getButtonData().isCancelButton()).findFirst().orElseThrow();
                        ((Button)pane.lookupButton(cancel)).fire();return null;
                    });
                }
                Files.write(output.resolve("layout.json"),Json.bytes(layout));return;
            }
            fx(()->{((TextField)scene.lookup("#bidAmount")).setText("150");((Button)scene.lookup("#bidSubmit")).fire();((Button)scene.lookup("#bidSubmit")).fire();return null;});
            waitUntil(()->checkLabel("Oferta przyjęta: 150"),15);TimeUnit.MILLISECONDS.sleep(700);screenshot("04-oferta-przedluzenie.png");fx(()->{((ScrollPane)scene.lookup("#scroll")).setVvalue(1);return null;});TimeUnit.MILLISECONDS.sleep(200);screenshot("04b-historia-ofert.png");fx(()->{((ScrollPane)scene.lookup("#scroll")).setVvalue(0);return null;});
            var a=Json.read(gateway.request("GET_AUCTION",Map.of("auctionId",auction)),Auction.class);if(a.bidCount()!=1)throw new AssertionError("Podwójne kliknięcie utworzyło wiele ofert");
            gateway.retry();waitUntil(()->!gateway.online(),3);waitUntil(gateway::online,20);gateway.request("GET_AUCTION",Map.of("auctionId",auction));
            fx(()->{((Button)scene.lookup("#historyNav")).fire();return null;});
            waitUntil(()->{try{return Json.read(gateway.request("GET_AUCTION",Map.of("auctionId",auction)),Auction.class).status()==Status.FINISHED;}catch(Exception e){return false;}},75);
            waitUntil(()->nodeExists("#openWonAuction"),12);
            screenshot("05a-wygrana.png");
            fx(()->{((Button)scene.lookup("#openWonAuction")).fire();return null;});
            waitUntil(()->nodeExists("#bidSubmit")&&!nodeExists("#winNotice"),10);
            if (gateway.unreadWin(gateway.user().id())!=null) throw new AssertionError("Powiadomienie nie zostało oznaczone jako przeczytane");
            waitUntil(()->checkLabel("Raport zapisany automatycznie"),10);
            waitUntil(()->rows("#offerHistory")==1,5);
            if(visible("#offersPrevious")||visible("#offersNext")||visible("#bidSubmit"))throw new AssertionError("Wynik jednej oferty zawiera zbędne przyciski");
            screenshot("05-wynik.png");gateway.export(auction,output.resolve("przykladowy-raport.txt"));
            if(System.getenv("BIDROOM_BOOTSTRAP_ADMIN_PASSWORD")!=null) offerPagingScenario();
            Platform.runLater(()->{try {var method=MainController.class.getDeclaredMethod("draftDialog",Auction.class);method.setAccessible(true);method.invoke(controller,new Object[]{null});}catch(Exception e){throw new RuntimeException(e);}});
            waitUntil(()->dialogPresent("Nowa aukcja"),5);
            fx(()->{DialogPane pane=currentDialog();((TextField)pane.lookup("#draftTitle")).setText("Aukcja utworzona przez formularz JavaFX");((TextArea)pane.lookup("#draftDescription")).setText("Weryfikacja zapisu szkicu i publikacji przez kontrolki interfejsu.");((TextField)pane.lookup("#draftDuration")).setText("1.5");ButtonType save=pane.getButtonTypes().stream().filter(b->b.getButtonData()==ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();((Button)pane.lookupButton(save)).fire();return null;});
            waitUntil(()->checkLabel("Aukcja utworzona przez formularz JavaFX"),10);waitUntil(()->checkLabel("Szkic"),5);
            Auction created=Json.read(gateway.request("LIST_AUCTIONS",Map.of("view","mine","query","Aukcja utworzona przez formularz JavaFX")).path("items").get(0),Auction.class);
            Auction pictured=PhotoTransfer.upload(gateway::request,created,Files.readAllBytes(Path.of("docs/reference/design/pk-pattern.png")));
            fx(()->{var method=MainController.class.getDeclaredMethod("renderDetail",Auction.class);method.setAccessible(true);method.invoke(controller,pictured);return null;});
            Platform.runLater(()->{Button publish=(Button)scene.getRoot().lookupAll(".button").stream().filter(n->n instanceof Button b&&b.getText().equals("Opublikuj")).findFirst().orElseThrow();publish.fire();});
            waitUntil(()->dialogPresent("Opublikować aukcję"),5);fx(()->{DialogPane pane=currentDialog();((Button)pane.lookupButton(ButtonType.OK)).fire();return null;});
            waitUntil(()->checkLabel("Aukcja została opublikowana"),10);TimeUnit.MILLISECONDS.sleep(500);screenshot("08-publikacja-formularz.png");
            if(System.getenv("BIDROOM_BOOTSTRAP_ADMIN_PASSWORD")!=null) {
                loginAsAdmin();
                adminScenario();
            }
            fx(()->{stage.setWidth(1060);stage.setHeight(640);return null;});
            waitUntil(()->{try{return fx(()->scene.getWidth()<1060&&scene.getHeight()<640);}catch(Exception e){return false;}},5);
            TimeUnit.MILLISECONDS.sleep(300);screenshot("07-mniejsze-okno.png");
        }
        private void loginAsAdmin() throws Exception {
            gateway.logout();
            gateway.login(System.getenv("BIDROOM_BOOTSTRAP_ADMIN_LOGIN"),System.getenv("BIDROOM_BOOTSTRAP_ADMIN_PASSWORD"));
            waitUntil(()->visible("#adminNav")&&checkLabel("Aukcje na żywo"),10);
        }
        private void offerPagingScenario() throws Exception {
            UUID many;
            try(RpcConnection owner=connectOwner()) {many=publishTestAuction(owner,"Torba PK · historia wielu ofert",300);}
            for(int i=0;i<21;i++) gateway.bid(many,100+10L*i);
            try(RpcConnection admin=connectAs(System.getenv("BIDROOM_BOOTSTRAP_ADMIN_LOGIN"),System.getenv("BIDROOM_BOOTSTRAP_ADMIN_PASSWORD"))) {
                admin.request("CANCEL_AUCTION",new Cancel(many,"Sprawdzono ciągłą historię ofert i wykres.")).checked();
            }
            click("#historyNav");
            waitUntil(()->nodeExists("#auction-"+many),10);
            fx(()->{((Button)scene.lookup("#auction-"+many).lookup(".button")).fire();return null;});
            waitUntil(()->rows("#offerHistory")==21&&visible("#bidChartBox"),10);
            if(visible("#offersPrevious")||visible("#offersNext")) throw new AssertionError("Historia ofert nie powinna dzielić ofert na osobne strony");
            var firstBid=fx(()->(Bid)((TableView<?>)scene.lookup("#offerHistory")).getItems().getFirst());
            var lastBid=fx(()->(Bid)((TableView<?>)scene.lookup("#offerHistory")).getItems().getLast());
            if(firstBid.sequence()!=1||lastBid.sequence()!=21) throw new AssertionError("Ciągła lista ofert nie obejmuje pełnego zakresu 1–21");
            TimeUnit.MILLISECONDS.sleep(200);
            screenshot("05b-wiele-ofert.png");
        }
        private void adminScenario() throws Exception {
            click("#adminNav");
            waitUntil(()->rows("#threadTable")>0,10);
            screenshot("09-panel-serwera.png");
            TableView<?> table=fx(()->(TableView<?>)scene.lookup("#threadTable"));
            fx(()->{table.getSortOrder().getFirst().setSortType(TableColumn.SortType.DESCENDING);return null;});
            TimeUnit.MILLISECONDS.sleep(2300);
            if(!fx(()->scene.lookup("#threadTable")==table&&descendingIds(table,"threadId")))throw new AssertionError("Stan serwera utracił sortowanie wątków");

            for(int i=21;i>0;i--) {
                gateway.request("ADMIN_CREATE_USER",new NewUser(login+"_test"+i,"Użytkownik testowy "+i,password,"USER"));
            }
            click("#adminAccounts");
            waitUntil(()->rows("#accountTable")==20,10);
            var first=accountIds();checkAscending(first);
            click("#accountTableNext");
            waitUntil(()->rows("#accountTable")>0&&rows("#accountTable")<20,8);
            var second=accountIds();checkAscending(second);
            if(first.getLast()>=second.getFirst())throw new AssertionError("Konta mają złą kolejność między stronami");
            click("#accountTablePrevious");
            waitUntil(()->rows("#accountTable")==20,8);
            fx(()->{var accounts=(TableView<?>)scene.lookup("#accountTable");accounts.getColumns().getFirst().setSortType(TableColumn.SortType.DESCENDING);return null;});
            waitUntil(()->{try{return !accountIds().isEmpty()&&accountIds().getFirst().equals(second.getLast());}catch(Exception e){return false;}},8);
            click("#adminAccounts");
            waitUntil(()->rows("#accountTable")==20,8);
            screenshot("09b-konta.png");
            click("#adminCreate");
            waitUntil(()->{try{return fx(()->currentDialog().lookup("#accountLogin")!=null);}catch(Exception e){return false;}},5);
            snapshot("09c-nowe-konto.png",fx(()->currentDialog().getScene()),false);
            fx(()->{accountSubmit().fire();return null;});
            if(!fx(()->((Label)currentDialog().lookup("#accountError")).getText().contains("Login")))
                throw new AssertionError("Brak lokalnej walidacji formularza");
            fillAccount(login,"Konto z formularza");
            waitUntil(()->{try{return fx(()->((Label)currentDialog().lookup("#accountError")).getText().contains("zajęty"));}catch(Exception e){return false;}},8);
            fillAccount(login+"_new","Konto z formularza");
            waitUntil(()->checkLabel("Utworzono konto "+login+"_new"),8);
            var record=gateway.request("ADMIN_LIST_USERS",Map.of("query",login+"_new")).path("items").get(0);
            if(!record.path("role").asText().equals("USER"))throw new AssertionError("Formularz zapisał błędną rolę");

            click("#adminLogs");
            waitUntil(()->rows("#logTable")>0,10);
            screenshot("06-logi.png");

            click("#adminChatLogs");
            waitUntil(()->rows("#chatLogTable")>=2,10);
            fx(()->{
                ((TableView<?>)scene.lookup("#chatLogTable")).getSelectionModel().select(0);
                return null;
            });
            TimeUnit.MILLISECONDS.sleep(200);
            screenshot("06b-logi-czatu.png");
        }
        private static boolean descendingIds(TableView<?> table,String field) {
            var ids=table.getItems().stream().map(item->((com.fasterxml.jackson.databind.JsonNode)item).path(field).asLong()).toList();
            return table.getSortOrder().getFirst().getSortType()==TableColumn.SortType.DESCENDING&&ids.equals(ids.stream().sorted(Comparator.reverseOrder()).toList());
        }
        private List<Long> accountIds() throws Exception {
            return fx(()->((TableView<?>)scene.lookup("#accountTable")).getItems().stream().map(row->((User)row).id()).toList());
        }
        private static void checkAscending(List<Long> ids) {
            if(!ids.equals(ids.stream().sorted().toList()))throw new AssertionError("Numery kont nie rosną liczbowo");
        }
        private Button accountSubmit() {
            DialogPane pane=currentDialog();
            return (Button)pane.lookupButton(pane.getButtonTypes().stream().filter(b->b.getButtonData()==ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow());
        }
        private void fillAccount(String handle,String display) throws Exception {
            fx(()->{
                DialogPane pane=currentDialog();
                ((TextField)pane.lookup("#accountLogin")).setText(handle);
                ((TextField)pane.lookup("#accountDisplay")).setText(display);
                ((TextField)pane.lookup("#accountPassword")).setText(password);
                accountSubmit().fire();return null;
            });
        }
        private void click(String selector) throws Exception { fx(()->{((Button)scene.lookup(selector)).fire();return null;}); }
        private int rows(String selector) { try{return fx(()->scene.lookup(selector) instanceof TableView<?> table?table.getItems().size():-1);}catch(Exception e){return -1;} }
        private boolean visible(String selector) {
            try{return fx(()->{for(Node n=scene.lookup(selector);n!=null;n=n.getParent()){if(!n.isVisible())return false;if(n==scene.getRoot())return true;}return false;});}
            catch(Exception e){return false;}
        }
        private boolean nodeExists(String selector) { try{return fx(()->scene.lookup(selector)!=null);}catch(Exception e){return false;} }
        private int arenaCardCount() { try{return fx(()->(int)scene.getRoot().lookupAll(".arena-card").stream().filter(n->!n.getStyleClass().contains("arena-skeleton")).count());}catch(Exception e){return 0;} }
        private DialogPane currentDialog() { return Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene()!=null&&w.getScene().getRoot() instanceof DialogPane).map(w->(DialogPane)w.getScene().getRoot()).findFirst().orElseThrow(); }
        private boolean dialogPresent(String header) { try{return fx(()->{try{return currentDialog().getHeaderText().contains(header);}catch(Exception e){return false;}});}catch(Exception e){return false;} }
        private boolean checkLabel(String contains) { try{return fx(()->scene.getRoot().lookupAll(".label").stream().anyMatch(n->n instanceof Label l&&l.getText()!=null&&l.getText().contains(contains)));}catch(Exception e){return false;} }
        private void screenshot(String name) throws Exception {
            snapshot(name,scene,true);
        }
        private void snapshot(String name,Scene target,boolean verifyLayout) throws Exception {
            BufferedImage image=fx(()->{if(verifyLayout)LayoutChecks.verify(target);WritableImage shot=target.snapshot(null);int w=(int)shot.getWidth(),h=(int)shot.getHeight();BufferedImage out=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<h;y++)for(int x=0;x<w;x++)out.setRGB(x,y,shot.getPixelReader().getArgb(x,y));return out;});
            ImageIO.write(image,"png",output.resolve(name).toFile());
        }
        private <T> T fx(Callable<T> call) throws Exception { FutureTask<T> task=new FutureTask<>(call);Platform.runLater(task);return task.get(10,TimeUnit.SECONDS); }
        private static void waitUntil(BooleanSupplier ready,int seconds) throws Exception { long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(!ready.getAsBoolean()&&System.nanoTime()<end)TimeUnit.MILLISECONDS.sleep(100);if(!ready.getAsBoolean())throw new AssertionError("Warunek GUI nie został osiągnięty w "+seconds+" s"); }
        @Override public void stop() { controller.stop();gateway.close();worker.shutdownNow();if(Boolean.getBoolean("bidroom.gui.failed"))System.exit(1); }
    }
}
