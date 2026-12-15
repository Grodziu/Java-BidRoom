package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.*;
import javafx.util.Duration;
import pl.edu.bidroom.client.*;
import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.*;
import java.io.File;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.*;

public final class MainController {
    @FXML private StackPane root;
    @FXML private VBox sidebar,content;
    @FXML private ScrollPane scroll,sidebarPane;
    @FXML private Label screenTitle,userName,connectionLabel,message;
    @FXML private Button activeNav,arenaNav,scheduledNav,biddingNav,wonNav,mineNav,historyNav,adminNav,logoutButton;
    @FXML private ToggleButton themeToggle,soundToggle;
    private PhotoViews photos;private ClientGateway gateway;private Stage stage;private Timeline ticker;private Long visibleUser;
    private ShopLookbook lookbook;
    private ArenaView arenaView;
    private final LinkedHashSet<UUID> arenaIds = new LinkedHashSet<>();
    private String preferredSort = "ENDING_SOON";
    private WinNotifications wins;
    private OutbidToast outbidToast;
    private final SoundEffects sounds = new SoundEffects();
    private static final PseudoClass SELECTED_NAV = PseudoClass.getPseudoClass("current");
    private static final PseudoClass ONLINE = PseudoClass.getPseudoClass("online");
    private String view="login",catalogQueryView="active";private int generation,catalogOffset;private boolean loading,bidAwaiting;
    private boolean catalogRefreshQueued;
    private ServerMonitor monitor;
    private Label reportStatus;private boolean reportReady,reportLoading;private long lastReport;
    private TextField search,amount;private ComboBox<String> category,sortBox;private TilePane cards;private HBox pagination;
    private FlowPane statsBar;
    private VBox outcomeCard;
    private final Deque<Integer> previousOffsets = new ArrayDeque<>();
    private Button nextPage,previousPage,bidButton;
    private Auction selected;private Label price,status,time,minimum,leader,ending,watchersLabel,overtimeBadge,extendFlash;
    private ProgressBar timeBar;
    private FlowPane quickBids;
    private PauseTransition flashHide;
    private BidChart bidChart;
    private OfferHistory offers;
    private boolean wasOnline;
    private final Map<Label,Instant> countdowns=new HashMap<>();
    private static final List<String> CATEGORY_CODES=List.of("ELECTRONICS","BOOKS","ACCESSORIES","OTHER");
    private static final List<String> CATEGORY_NAMES=List.of("Elektronika","Nauka i książki","Akcesoria","Inne");
    private static final List<String> SORT_CODES=List.of("ENDING_SOON","MOST_BIDS","HIGHEST_PRICE","NEWEST");
    private static final List<String> SORT_NAMES=List.of("Kończące się wkrótce","Najwięcej ofert","Najwyższa cena","Najnowsze");
    private static final ZoneId ZONE=ZoneId.of("Europe/Warsaw");
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZONE);
    private static final DateTimeFormatter COMPACT_DATE=DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZONE);
    private static final DateTimeFormatter LOG_DATE=DateTimeFormatter.ofPattern("dd.MM HH:mm:ss.SSS").withZone(ZONE);
    public void initializeGateway(ClientGateway gateway,Stage stage) {
        this.gateway=gateway;this.photos=new PhotoViews(gateway);this.stage=stage;
        wins = new WinNotifications(root,gateway,this::openAuction,sounds::playWin);
        outbidToast = new OutbidToast(root,this::openAuction);
        ClientPreferences prefs = gateway.preferences();
        preferredSort = prefs.catalogSort();
        sounds.setEnabled(prefs.soundEnabled());
        if (themeToggle!=null) {
            themeToggle.setSelected(prefs.lightTheme());
            applyTheme(prefs.lightTheme());
            themeToggle.setOnAction(e -> {
                boolean light = themeToggle.isSelected();
                applyTheme(light);
                persistPreferences();
            });
        }
        if (soundToggle!=null) {
            soundToggle.setSelected(prefs.soundEnabled());
            soundToggle.setText(prefs.soundEnabled() ? "Dźwięki: Wł." : "Dźwięki: Wył.");
            soundToggle.setOnAction(e -> {
                boolean on = soundToggle.isSelected();
                sounds.setEnabled(on);
                soundToggle.setText(on ? "Dźwięki: Wł." : "Dźwięki: Wył.");
                if (on) sounds.playBid();
                persistPreferences();
            });
        }
        sidebarPane.viewportBoundsProperty().addListener((o,old,bounds)->sidebar.setMinHeight(bounds.getHeight()));
        message.visibleProperty().bind(message.textProperty().isNotEmpty());
        message.managedProperty().bind(message.visibleProperty());
        sidebarPane.managedProperty().bind(sidebarPane.visibleProperty());
        logoutButton.managedProperty().bind(logoutButton.visibleProperty());
        adminNav.managedProperty().bind(adminNav.visibleProperty());
        userName.managedProperty().bind(userName.visibleProperty());
        syncHeader(gateway.user());
        content.setMinWidth(0);showLogin(false);
        ticker=new Timeline(new KeyFrame(Duration.millis(250),event->tick()));ticker.setCycleCount(Timeline.INDEFINITE);ticker.play();
    }
    public void stop() {
        if(ticker!=null)ticker.stop();
        if(flashHide!=null)flashHide.stop();
        if(photos!=null)photos.close();
        if(wins!=null)wins.close();
        if(outbidToast!=null)outbidToast.close();
        sounds.close();
        stopArena();
        stopLookbook();
    }

    private void applyTheme(boolean light) {
        if (light) {
            if (!root.getStyleClass().contains("light-theme")) root.getStyleClass().add("light-theme");
            if (themeToggle!=null) themeToggle.setText("Motyw: Ciemny");
        } else {
            root.getStyleClass().remove("light-theme");
            if (themeToggle!=null) themeToggle.setText("Motyw: Jasny PK");
        }
    }

    private void persistPreferences() {
        boolean light = themeToggle!=null && themeToggle.isSelected();
        boolean sound = soundToggle!=null && soundToggle.isSelected();
        gateway.savePreferences(new ClientPreferences(light, sound, preferredSort));
    }

    private void stopArena() {
        if (arenaView!=null) {
            arenaView.dispose();
            arenaView = null;
        }
        if (gateway!=null) gateway.unsubscribeArena();
    }

    private void stopLookbook() {
        if (lookbook!=null) {
            lookbook.stop();
            lookbook = null;
        }
    }

    private void syncHeader(User user) {
        boolean online = gateway.online();
        String statusText = gateway.status();
        if (!Objects.equals(connectionLabel.getUserData(),statusText)) {
            String connection = online ? "Połączono" :
                statusText.startsWith("Łączenie") ? "Łączenie…" : "Ponawianie…";
            connectionLabel.setText(connection);
            connectionLabel.setTooltip(new Tooltip(statusText));
            connectionLabel.setUserData(statusText);
        }
        connectionLabel.pseudoClassStateChanged(ONLINE,online);
        sidebarPane.setVisible(user!=null);
        logoutButton.setVisible(user!=null);
        adminNav.setVisible(user!=null&&user.admin());
        userName.setVisible(user!=null);
        if (user==null) {
            userName.setGraphic(null);
            userName.setText("");
            userName.setTooltip(null);
        } else if (userName.getGraphic()==null||!Objects.equals(userName.getUserData(),user.id())) {
            userName.setText(user.displayName());
            userName.setTooltip(new Tooltip(user.displayName()));
            userName.setGraphic(Visuals.avatar(user.id(),28));
            userName.setUserData(user.id());
        }
    }

    private void selectNav(Button current) {
        for (Button nav : List.of(activeNav,arenaNav,scheduledNav,biddingNav,wonNav,mineNav,historyNav,adminNav)) {
            nav.pseudoClassStateChanged(SELECTED_NAV,nav==current);
        }
    }

    private void tick() {
        User user=gateway.user();
        if(user==null&&visibleUser!=null) { visibleUser=null;outbidToast.close();showLogin(false); }
        else if(user!=null&&!user.id().equals(visibleUser)) { visibleUser=user.id();showCatalog("active"); }
        syncHeader(user);
        wins.tick(user);
        if(user!=null) {
            JsonNode outbid=gateway.pollOutbid();
            if(outbid!=null) {
                sounds.playOutbid();
                boolean viewingSame=selected!=null&&selected.auctionId().toString().equals(outbid.path("auctionId").asText());
                if(!viewingSame) outbidToast.show(outbid);
            }
            JsonNode ended=gateway.pollOwnerEnded();
            if(ended!=null) {
                boolean viewingSame=selected!=null&&selected.auctionId().toString().equals(ended.path("auctionId").asText());
                if(!viewingSame) outbidToast.showOwnerEnded(ended);
            }
        }
        if(view.equals("admin-stats")) monitor.refresh();
        if(view.equals("arena")&&arenaView!=null) {
            var arenaUpdates=gateway.pollArenaSnapshots();
            if(!arenaUpdates.isEmpty()) arenaView.applySnapshots(arenaUpdates);
            arenaView.tick();
        }
        boolean online=gateway.online();
        if(online&&!wasOnline&&selected!=null) offers.refresh();
        wasOnline=online;
        if(selected!=null&&selected.status().terminal()&&!reportReady&&System.nanoTime()-lastReport>2_000_000_000L)refreshReport();
        Wire snapshot=gateway.pollSnapshot();if(snapshot!=null&&selected!=null&&selected.auctionId().toString().equals(snapshot.payload().path("auctionId").asText()))updateAuction(Json.read(snapshot.payload(),Auction.class));
        if(gateway.pollCatalogDirty()&&isCatalog()) { if(loading)catalogRefreshQueued=true;else refreshCatalog(); }
        String notice=gateway.pollNotice();if(notice!=null)message(notice,false);
        countdowns.forEach((label,end)->{
            label.setText(cardCountdown(end));
            boolean urgent=secondsLeft(end)<60;
            if(urgent) { if(!label.getStyleClass().contains("card-time-urgent")) label.getStyleClass().add("card-time-urgent"); }
            else label.getStyleClass().remove("card-time-urgent");
        });
        if(selected!=null&&time!=null) {
            if(watchersLabel!=null) watchersLabel.setText(watchersText(gateway.watchers()));
            time.setText(selected.status()==Status.SCHEDULED?"Start za "+remaining(selected.startAt()):selected.status()==Status.ACTIVE?remaining(selected.endAt()):statusName(selected.status()));
            updateLiveTimingVisuals(selected);
            bidButton.setDisable(bidAwaiting||!gateway.online()||user==null||selected.ownerId().equals(user.id())||selected.status()!=Status.ACTIVE);
        }
    }
    private void showLogin(boolean register) {
        stopArena();
        stopLookbook();
        selectNav(null);
        message("",false);
        generation++;view="login";selected=null;countdowns.clear();content.getChildren().clear();screenTitle.setText(register?"Załóż konto":"Witaj w BidRoom");
        ImageView emblem=new ImageView(new Image(getClass().getResource("/ui/assets/pk-symbol.png").toExternalForm()));
        emblem.setFitWidth(30);emblem.setFitHeight(30);emblem.setPreserveRatio(true);
        StackPane badge=new StackPane(emblem);badge.getStyleClass().add("institution-mark");
        HBox institution=new HBox(12,badge,new VBox(2,label("Politechnika Krakowska","team-names"),label("Projekt studencki","project-meta")));
        institution.setAlignment(Pos.CENTER_LEFT);
        VBox credits=new VBox(5,label("Piotr Grodny • Marcin Gurdziel • Oliwia Jarosz","team-names"),label("Programowanie w języku Java","project-course"),label("Informatyka w inżynierii komputerowej\n5. semestr • grupa P1 • rok 2026/2027","project-meta"));
        credits.setId("projectCredits");
        Region accent=new Region();accent.getStyleClass().add("faculty-stripe");
        Region spacer=new Region();VBox.setVgrow(spacer,Priority.ALWAYS);
        VBox hero=new VBox(14,institution,label("BidRoom","hero-title"),accent,label("Aukcje na żywo w wirtualnych punktach.","hero-copy"),spacer,new Separator(),credits);
        hero.getStyleClass().add("login-intro");hero.setMinWidth(0);hero.setMaxWidth(Double.MAX_VALUE);
        TextField login=field("np. anna.nowak");login.setId("login");
        PasswordInput password=new PasswordInput("password",register?"12–128 znaków":"");
        TextField display=field("Imię lub pseudonim");
        PasswordField repeated=new PasswordField();
        VBox form=new VBox(14,label(register?"Rejestracja":"Zaloguj się","login-title"),labelled("Login",login));
        if(register)form.getChildren().add(labelled("Nazwa wyświetlana",display));
        form.getChildren().add(labelledPassword("Hasło",password));
        if(register)form.getChildren().add(labelled("Powtórz hasło",repeated));
        Button submit=button(register?"Utwórz konto":"Zaloguj się",null);submit.setId("loginSubmit");submit.setDefaultButton(true);submit.setMaxWidth(Double.MAX_VALUE);
        submit.setOnAction(e->{
            String loginValue=login.getText(),passwordValue=password.getText(),displayValue=display.getText();
            if(register&&!passwordValue.equals(repeated.getText())) { message("Hasła muszą być jednakowe.",true);return; }
            run(submit,()-> { if(register)gateway.register(loginValue,displayValue,passwordValue);return gateway.login(loginValue,passwordValue); },u->{password.clear();repeated.clear();visibleUser=u.id();showCatalog("active");});
        });
        Button change=button(register?"Mam już konto":"Zarejestruj się",()->showLogin(!register));change.getStyleClass().add("secondary");change.setMaxWidth(Double.MAX_VALUE);
        form.getChildren().addAll(submit,change);form.getStyleClass().add("login-form");form.setMinWidth(0);form.setMaxWidth(Double.MAX_VALUE);
        GridPane columns=new GridPane();columns.setId("loginColumns");columns.getStyleClass().add("login-columns");columns.setMinWidth(0);columns.setMaxWidth(880);
        Consumer<Boolean> arrange=wide->{
            columns.getChildren().clear();columns.getColumnConstraints().clear();
            ColumnConstraints first=new ColumnConstraints();first.setPercentWidth(wide?53:100);columns.getColumnConstraints().add(first);
            if(wide) {
                ColumnConstraints second=new ColumnConstraints();second.setPercentWidth(47);columns.getColumnConstraints().add(second);
                columns.add(hero,0,0);columns.add(form,1,0);
            } else { columns.add(form,0,0);columns.add(hero,0,1); }
            columns.pseudoClassStateChanged(PseudoClass.getPseudoClass("stacked"),!wide);
        };
        columns.widthProperty().addListener((o,old,width)->{if((old.doubleValue()>=680)!=(width.doubleValue()>=680))arrange.accept(width.doubleValue()>=680);});
        arrange.accept(false);
        StackPane centered=new StackPane(columns);centered.getStyleClass().add("login-shell");
        content.getChildren().add(centered);scroll.setVvalue(0);
        Platform.runLater(()->{if(login.getScene()!=null)login.requestFocus();});
    }
    @FXML private void activeCatalog(){showCatalog("active");}@FXML private void arenaView(){showArena();}@FXML private void scheduledCatalog(){showCatalog("scheduled");}@FXML private void biddingCatalog(){showCatalog("bidding");}@FXML private void wonCatalog(){showCatalog("won");}@FXML private void myCatalog(){showCatalog("mine");}@FXML private void historyCatalog(){showCatalog("history");}
    @FXML private void retry(){gateway.retry();message("Ponawianie połączenia…",false);}
    @FXML private void logout(){run(logoutButton,()->{gateway.logout();return true;},x->{visibleUser=null;arenaIds.clear();stopArena();outbidToast.close();showLogin(false);});}
    private boolean isCatalog(){return Set.of("active","scheduled","bidding","won","mine","history").contains(view);}
    private void showCatalog(String kind) {
        if (gateway.user()==null) return;
        stopArena();
        gateway.unsubscribeCurrent();
        generation++;
        view = kind;
        catalogQueryView = kind;
        selected = null;
        catalogOffset = 0;
        previousOffsets.clear();
        loading = false;
        catalogRefreshQueued = false;
        countdowns.clear();
        stopLookbook();
        content.getChildren().clear();
        message("",false);
        screenTitle.setText(switch(kind) {
            case "mine" -> "Moje aukcje";
            case "bidding" -> "Licytowane aukcje";
            case "won" -> "Wygrane aukcje";
            case "history" -> "Historia aukcji";
            case "scheduled" -> "Zaplanowane aukcje";
            default -> "Aukcje na żywo";
        });
        selectNav(switch(kind) {
            case "mine" -> mineNav;
            case "bidding" -> biddingNav;
            case "won" -> wonNav;
            case "history" -> historyNav;
            case "scheduled" -> scheduledNav;
            default -> activeNav;
        });

        if (kind.equals("active")||kind.equals("scheduled")) {
            lookbook = new ShopLookbook(scroll.heightProperty());
            content.getChildren().add(lookbook);
        }
        statsBar = null;
        if (kind.equals("mine")||kind.equals("bidding")||kind.equals("won")) {
            statsBar = new FlowPane(10,10);
            statsBar.getStyleClass().add("user-stats-bar");
            statsBar.getChildren().setAll(
                statPill("Prowadzisz","—","accent-mint"),
                statPill("Przebito Cię","—","accent-pink"),
                statPill("Wygrane","—","accent-cyan"),
                statPill("Złożone oferty","—","accent-violet"),
                statPill("Wystawione","—","accent-amber")
            );
            content.getChildren().add(statsBar);
            loadUserStats(generation);
        }
        FlowPane subfilters = buildSubfilters(kind);
        search = field("Szukaj po tytule…");
        search.setAccessibleText("Tytuł aukcji");
        search.setPrefWidth(168);
        category = new ComboBox<>();
        category.setAccessibleText("Kategoria aukcji");
        category.setPrefWidth(182);
        category.getItems().add("Wszystkie kategorie");
        category.getItems().addAll(CATEGORY_NAMES);
        category.getSelectionModel().select(0);
        sortBox = new ComboBox<>();
        sortBox.setId("catalogSort");
        sortBox.setAccessibleText("Sortowanie aukcji");
        sortBox.setPrefWidth(188);
        sortBox.getItems().addAll(SORT_NAMES);
        int preferredIndex = Math.max(0, SORT_CODES.indexOf(preferredSort));
        sortBox.getSelectionModel().select(kind.equals("active") ? preferredIndex : 3);
        Button find = button("Szukaj",this::resetCatalogPage);
        find.getStyleClass().add("secondary");
        search.setOnAction(event -> find.fire());
        category.setOnAction(event -> resetCatalogPage());
        sortBox.setOnAction(event -> {
            if (kind.equals("active")) {
                int idx = Math.max(0, sortBox.getSelectionModel().getSelectedIndex());
                preferredSort = SORT_CODES.get(idx);
                persistPreferences();
            }
            resetCatalogPage();
        });
        Button create = button("+ Nowa aukcja",() -> draftDialog(null));
        FlowPane filters = new FlowPane(10,10,search,category,sortBox,find,create);
        if (Set.of("bidding","won","mine","history").contains(kind)) {
            Button exportCsv = button("Eksportuj CSV", () -> exportCatalogCsv(catalogQueryView, search.getText(), selectedCategoryCode()));
            exportCsv.getStyleClass().add("secondary");
            exportCsv.setId("exportCatalogCsv");
            filters.getChildren().add(exportCsv);
        }
        filters.setAlignment(Pos.CENTER_LEFT);
        filters.getStyleClass().add("catalog-filters");
        cards = new TilePane(16,16);
        cards.setMinWidth(0);
        cards.setTileAlignment(Pos.TOP_CENTER);
        TilePane catalog=cards;
        catalog.prefTileWidthProperty().bind(Bindings.createDoubleBinding(() -> {
            double width=catalog.getWidth();
            int columns=Math.clamp((int)((width+16)/266),1,Math.clamp(catalog.getChildren().size(),1,4));
            return Math.clamp(Math.floor((width-(columns-1)*16)/columns),228,450);
        },catalog.widthProperty(),catalog.getChildren()));
        previousPage = button("‹ Poprzednia",() -> {
            if (!previousOffsets.isEmpty()) {
                catalogOffset = previousOffsets.pop();
                refreshCatalog();
            }
        });
        nextPage = button("Następna ›",null);
        previousPage.getStyleClass().add("secondary");
        nextPage.getStyleClass().add("secondary");
        pagination = new HBox(10,previousPage,nextPage);
        setVisibleAndManaged(pagination,false);
        content.getChildren().add(filters);
        if (subfilters!=null) content.getChildren().add(subfilters);
        content.getChildren().addAll(cards,pagination);
        scroll.setVvalue(0);
        refreshCatalog();
    }

    private void loadUserStats(int stamp) {
        run(null,()->gateway.request("GET_USER_STATS",Map.of()),stats->{
            if(stamp!=generation||statsBar==null)return;
            statsBar.getChildren().setAll(
                statPill("Prowadzisz",String.valueOf(stats.path("activeLeading").asLong()),"accent-mint"),
                statPill("Przebito Cię",String.valueOf(stats.path("activeOutbid").asLong()),"accent-pink"),
                statPill("Wygrane",String.valueOf(stats.path("wonAuctions").asLong()),"accent-cyan"),
                statPill("Złożone oferty",String.valueOf(stats.path("totalBids").asLong()),"accent-violet"),
                statPill("Wystawione",String.valueOf(stats.path("createdAuctions").asLong()),"accent-amber")
            );
        },()->{});
    }

    private static VBox statPill(String labelText,String valueText,String accent) {
        Label val=label(valueText,"stat-pill-value");
        VBox box=new VBox(2,label(labelText,"card-caption"),val);
        box.getStyleClass().addAll("stat-pill",accent);
        return box;
    }

    private FlowPane buildSubfilters(String kind) {
        List<String[]> options = switch(kind) {
            case "bidding" -> List.of(new String[]{"bidding","Wszystkie licytowane"},new String[]{"bidding_active","Tylko trwające"},new String[]{"won","Wygrane"});
            case "won" -> List.of(new String[]{"won","Wszystkie wygrane"},new String[]{"won_unacked","Do potwierdzenia"},new String[]{"won_acked","Potwierdzone"});
            case "mine" -> List.of(new String[]{"mine","Wszystkie moje"},new String[]{"mine_active","Aktywne i zaplanowane"},new String[]{"mine_drafts","Szkice"},new String[]{"mine_finished","Rozstrzygnięte"});
            case "history" -> List.of(new String[]{"history","Cała historia"},new String[]{"won","Wygrane przeze mnie"},new String[]{"mine_finished","Wystawione przeze mnie"});
            default -> List.of();
        };
        if (options.isEmpty()) return null;
        FlowPane bar = new FlowPane(8,8);
        bar.getStyleClass().add("subfilter-bar");
        List<Button> buttons = new ArrayList<>();
        for (String[] opt : options) {
            Button b = button(opt[1], null);
            b.getStyleClass().addAll("admin-tab", "subfilter-pill");
            b.setUserData(opt[0]);
            b.pseudoClassStateChanged(SELECTED_NAV, opt[0].equals(catalogQueryView));
            b.setOnAction(e -> {
                catalogQueryView = opt[0];
                buttons.forEach(btn -> btn.pseudoClassStateChanged(SELECTED_NAV, opt[0].equals(btn.getUserData())));
                resetCatalogPage();
            });
            buttons.add(b);
            bar.getChildren().add(b);
        }
        return bar;
    }

    private void resetCatalogPage() {
        catalogOffset = 0;
        previousOffsets.clear();
        refreshCatalog();
    }
    private void refreshCatalog() {
        if(!isCatalog()||gateway.user()==null)return;if(loading){catalogRefreshQueued=true;return;}loading=true;int stamp=generation,offset=catalogOffset;String query=search.getText(),kind=catalogQueryView;int catIndex=category.getSelectionModel().getSelectedIndex();String cat=catIndex<=0?"":CATEGORY_CODES.get(catIndex-1);
        int sortIndex=sortBox==null?3:Math.max(0,sortBox.getSelectionModel().getSelectedIndex());String sort=SORT_CODES.get(sortIndex);
        run(null,()->gateway.request("LIST_AUCTIONS",Map.of("view",kind,"query",query,"category",cat,"sort",sort,"offset",offset,"pageSize",12)),result->{
            if(stamp!=generation)return;loading=false;cards.getChildren().clear();countdowns.clear();
            for(JsonNode item:result.path("items"))cards.getChildren().add(auctionCard(Json.read(item,Auction.class)));
            if (cards.getChildren().isEmpty()) {
                Label empty = label(query.isBlank()&&cat.isEmpty() ? emptyCatalogText(kind) : "Brak aukcji pasujących do filtrów.","empty-catalog");
                cards.getChildren().add(empty);
            }
            boolean more = result.path("hasMore").asBoolean();
            setVisibleAndManaged(pagination,!previousOffsets.isEmpty()||more);
            previousPage.setDisable(previousOffsets.isEmpty());
            nextPage.setDisable(!more);
            int next = result.path("nextOffset").asInt();
            nextPage.setOnAction(event -> {
                previousOffsets.push(offset);
                catalogOffset = next;
                refreshCatalog();
            });
            if(statsBar!=null) loadUserStats(stamp);
            if(catalogRefreshQueued) { catalogRefreshQueued=false;refreshCatalog(); }
        },()->{if(stamp==generation)loading=false;});
    }

    private static String emptyCatalogText(String kind) {
        return switch (kind) {
            case "scheduled" -> "Brak zaplanowanych aukcji.";
            case "bidding", "bidding_active" -> "Nie bierzesz jeszcze udziału w żadnej licytacji. Otwórz aukcję w katalogu i złóż ofertę!";
            case "won", "won_unacked", "won_acked" -> "Brak wygranych aukcji w tym filtrze.";
            case "mine", "mine_active", "mine_drafts", "mine_finished" -> "Brak Twoich aukcji w tym widoku.";
            case "history" -> "Brak zakończonych aukcji.";
            default -> "W tej chwili nie trwa żadna aukcja.";
        };
    }

    private static void setVisibleAndManaged(Node node,boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private Node auctionCard(Auction a) {
        Label state = label(statusName(a.status()),"auction-status");
        state.getStyleClass().add("status-"+a.status().name().toLowerCase(Locale.ROOT));
        Label categoryLabel = label(categoryName(a.category()),"card-category");
        String accent=Visuals.categoryStyle(a.category());
        categoryLabel.getStyleClass().add(accent);
        FlowPane meta = new FlowPane(6,6,state,categoryLabel);
        meta.setAlignment(Pos.CENTER_LEFT);
        User currentUser = gateway.user();
        if (currentUser!=null && a.status()==Status.ACTIVE) {
            if (currentUser.id().equals(a.leaderId())) meta.getChildren().add(label("Prowadzisz","badge-leading"));
            else if (view.equals("bidding")) meta.getChildren().add(label("Przebito Cię","badge-outbid"));
        } else if (currentUser!=null && a.status()==Status.FINISHED && currentUser.id().equals(a.leaderId())) {
            meta.getChildren().add(label("Wygrana","badge-leading"));
        }
        if (a.status()==Status.ACTIVE && a.bidCount()>=3) {
            meta.getChildren().add(label("★ Gorąca","badge-hot"));
        }

        Label title = label(a.title(),"auction-title");
        title.setMinHeight(42);
        Label seller = label(a.ownerName(),"subtitle");
        Label amount = label(points(a.currentPrice()==null ? a.startingPrice() : a.currentPrice()),"catalog-price");
        String priceCaption = a.currentPrice()==null ? "Cena wywoławcza" :
            a.status()==Status.ACTIVE ? "Najwyższa oferta · "+offersCount(a.bidCount()) :
            a.status()==Status.FINISHED ? "Cena końcowa" : "Ostatnia oferta";
        VBox value = new VBox(1,label(priceCaption,"card-caption"),amount);
        Label remaining = label("","card-time");
        if (a.status()==Status.ACTIVE) {
            remaining.setText(cardCountdown(a.endAt()));
            if (secondsLeft(a.endAt())<60) remaining.getStyleClass().add("card-time-urgent");
            countdowns.put(remaining,a.endAt());
        }
        else if (a.status()==Status.SCHEDULED) remaining.setText("Start "+COMPACT_DATE.format(a.startAt()));
        else remaining.setText(offersCount(a.bidCount()));
        HBox figures = new HBox(8,value,remaining);
        figures.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(value,Priority.ALWAYS);
        Button open = button("Otwórz aukcję →",() -> openAuction(a.auctionId()));
        open.getStyleClass().add("secondary");
        open.setMaxWidth(Double.MAX_VALUE);
        StackPane photo=photos.create(a,242,154);
        photo.setMinWidth(0);photo.setMaxWidth(Double.MAX_VALUE);
        photo.getStyleClass().add("catalog-photo");
        VBox box = new VBox(9,photo,meta,title,seller,figures,open);
        box.setId("auction-"+a.auctionId());
        box.setMinWidth(0);box.prefWidthProperty().bind(cards.prefTileWidthProperty());
        box.setMaxWidth(Double.MAX_VALUE);
        box.getStyleClass().addAll("card","auction-card",accent);
        return box;
    }
    private String selectedCategoryCode() {
        int catIndex = category==null ? 0 : category.getSelectionModel().getSelectedIndex();
        return catIndex<=0 ? "" : CATEGORY_CODES.get(catIndex-1);
    }

    private void showArena() {
        if (gateway.user()==null) return;
        stopLookbook();
        stopArena();
        gateway.unsubscribeCurrent();
        generation++;
        view = "arena";
        selected = null;
        countdowns.clear();
        content.getChildren().clear();
        message("",false);
        screenTitle.setText("Arena na żywo (2–4 aukcje)");
        selectNav(arenaNav);

        arenaView = new ArenaView(
            gateway, sounds,
            this::pickArenaAuctions,
            this::autoFillArena,
            this::openAuction,
            id -> { arenaIds.remove(id); loadArena(); },
            this::message,
            MainController::categoryName,
            MainController::statusName
        );
        content.getChildren().add(arenaView);
        scroll.setVvalue(0);
        if (arenaIds.isEmpty()) autoFillArena();
        else loadArena();
    }

    private void loadArena() {
        int stamp = generation;
        List<UUID> ids = List.copyOf(arenaIds);
        if (ids.isEmpty()) {
            gateway.unsubscribeArena();
            if (arenaView!=null) arenaView.renderAuctions(List.of());
            return;
        }
        message("Łączenie z subskrypcjami Areny…",false);
        run(null, () -> gateway.subscribeArena(ids), snapshots -> {
            if (stamp!=generation || arenaView==null) return;
            arenaIds.clear();
            snapshots.forEach(a -> arenaIds.add(a.auctionId()));
            arenaView.renderAuctions(snapshots);
            message("",false);
        });
    }

    private void autoFillArena() {
        int stamp = generation;
        message("Wyszukiwanie aktywnych aukcji do Areny…",false);
        run(null, () -> {
            JsonNode res = gateway.request("LIST_AUCTIONS", Map.of("view","active","query","","category","","sort","ENDING_SOON","offset",0,"pageSize",4));
            List<UUID> ids = res.path("items").valueStream().map(n -> UUID.fromString(n.path("auctionId").asText())).limit(4).toList();
            return gateway.subscribeArena(ids);
        }, snapshots -> {
            if (stamp!=generation || arenaView==null) return;
            arenaIds.clear();
            snapshots.forEach(a -> arenaIds.add(a.auctionId()));
            arenaView.renderAuctions(snapshots);
            message(snapshots.isEmpty() ? "Brak aktywnych aukcji do przypięcia." : "Przypięto aktywne aukcje do Areny: "+snapshots.size()+".", false);
        });
    }

    private void pickArenaAuctions() {
        int stamp = generation;
        message("Pobieranie listy aktywnych aukcji…",false);
        run(null, () -> gateway.request("LIST_AUCTIONS", Map.of("view","active","query","","category","","sort","ENDING_SOON","offset",0,"pageSize",24)), res -> {
            if (stamp!=generation) return;
            message("",false);
            List<Auction> active = res.path("items").valueStream().map(n -> Json.read(n,Auction.class)).toList();
            if (active.isEmpty()) { message("Brak aktywnych aukcji do wyboru.",false); return; }
            Dialog<ButtonType> d = dialog("Wybierz aukcje do Areny (maks. 4)");
            ButtonType applyBtn = new ButtonType("Zastosuj", ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelBtn = new ButtonType("Anuluj", ButtonBar.ButtonData.CANCEL_CLOSE);
            d.getDialogPane().getButtonTypes().addAll(cancelBtn, applyBtn);
            ((Button)d.getDialogPane().lookupButton(cancelBtn)).getStyleClass().add("secondary");
            VBox list = new VBox(8);
            Label counter = label("Wybrano: "+arenaIds.size()+" / 4", "subtitle");
            List<CheckBox> boxes = new ArrayList<>();
            Map<CheckBox, UUID> idMap = new LinkedHashMap<>();
            Runnable syncLimit = () -> {
                long checked = boxes.stream().filter(CheckBox::isSelected).count();
                counter.setText("Wybrano: "+checked+" / 4");
                for (CheckBox cb : boxes) cb.setDisable(!cb.isSelected() && checked >= 4);
            };
            for (Auction a : active) {
                long priceVal = a.currentPrice()==null ? a.startingPrice() : a.currentPrice();
                CheckBox cb = new CheckBox("#"+a.auctionNumber()+" · "+a.title()+" ("+points(priceVal)+")");
                cb.setSelected(arenaIds.contains(a.auctionId()));
                cb.setWrapText(true);
                cb.selectedProperty().addListener((o,old,val) -> syncLimit.run());
                boxes.add(cb);
                idMap.put(cb, a.auctionId());
                list.getChildren().add(cb);
            }
            syncLimit.run();
            ScrollPane pane = new ScrollPane(list);
            pane.setFitToWidth(true);
            pane.setPrefViewportHeight(320);
            d.getDialogPane().setPrefWidth(540);
            d.getDialogPane().setContent(new VBox(10, counter, pane));
            d.showAndWait().filter(b -> b==applyBtn).ifPresent(b -> {
                arenaIds.clear();
                for (var entry : idMap.entrySet()) {
                    if (entry.getKey().isSelected() && arenaIds.size()<4) arenaIds.add(entry.getValue());
                }
                loadArena();
            });
        });
    }

    private void exportCatalogCsv(String queryView, String queryText, String categoryCode) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Eksportuj podsumowanie aukcji do CSV");
        chooser.setInitialFileName("bidroom-"+queryView+".csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Plik CSV (Excel UTF-8)","*.csv"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;
        String q = queryText==null ? "" : queryText.strip();
        String cat = categoryCode==null ? "" : categoryCode;
        message("Eksportowanie podsumowania CSV…",false);
        run(null, () -> {
            List<Auction> all = new ArrayList<>();
            int offset = 0;
            while (all.size() < 500) {
                JsonNode res = gateway.request("LIST_AUCTIONS", Map.of("view",queryView,"query",q,"category",cat,"sort","NEWEST","offset",offset,"pageSize",50));
                List<Auction> page = res.path("items").valueStream().map(n -> Json.read(n,Auction.class)).toList();
                all.addAll(page);
                if (!res.path("hasMore").asBoolean() || page.isEmpty()) break;
                offset = res.path("nextOffset").asInt();
            }
            String csv = CsvExporter.auctionsCsv(all, MainController::categoryName, MainController::statusName, MainController::date);
            CsvExporter.write(file.toPath(), csv);
            return all.size();
        }, count -> message("Zapisano podsumowanie CSV ("+count+" pozycji): "+file.getName(), false));
    }

    private void exportBidsCsv(Auction a) {
        if (a == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Eksportuj historię ofert do CSV");
        chooser.setInitialFileName("aukcja-"+a.auctionNumber()+"-oferty.csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Plik CSV (Excel UTF-8)","*.csv"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;
        message("Eksportowanie ofert do CSV…",false);
        run(null, () -> {
            List<Bid> all = new ArrayList<>();
            long after = 0;
            while (all.size() < 2000) {
                JsonNode res = gateway.request("GET_BIDS", Map.of("auctionId",a.auctionId(),"afterSequence",after,"limit",100));
                List<Bid> page = res.path("items").valueStream().map(n -> Json.read(n,Bid.class)).toList();
                all.addAll(page);
                if (!res.path("hasMore").asBoolean() || page.isEmpty()) break;
                after = res.path("nextSequence").asLong();
            }
            String csv = CsvExporter.bidsCsv(a, all, MainController::date);
            CsvExporter.write(file.toPath(), csv);
            return all.size();
        }, count -> message("Zapisano oferty CSV ("+count+" pozycji): "+file.getName(), false));
    }

    private void openAuction(UUID id) {
        stopArena();
        int stamp=++generation;view="detail";selected=null;countdowns.clear();message("Pobieranie aktualnego stanu…",false);
        run(null,()->gateway.subscribe(id),a->{if(stamp!=generation)return;renderDetail(a);scroll.setVvalue(0);message("",false);});
    }
    private void renderDetail(Auction a) {
        stopLookbook();
        boolean keepHistory=selected!=null&&selected.auctionId().equals(a.auctionId())&&offers!=null&&bidChart!=null;
        selected=a;content.getChildren().clear();screenTitle.setText("Aukcja #"+a.auctionNumber());
        Label title=label(a.title(),"card-title"),description=label(a.description(),"subtitle");description.setWrapText(true);description.setMaxWidth(900);
        status=label("","eyebrow");status.getStyleClass().add(Visuals.categoryStyle(a.category()));
        watchersLabel=label(watchersText(gateway.watchers()),"watchers-pill");
        watchersLabel.setId("watchersBadge");
        HBox topMeta=new HBox(12,status,watchersLabel);topMeta.setAlignment(Pos.CENTER_LEFT);
        price=label("","price");time=label("","timer");minimum=label("","subtitle");leader=label("","subtitle");ending=label("","subtitle");
        overtimeBadge=label("⚡ Dogrywka aktywna (< 60 s) · Oferta doda do +30 s","overtime-badge");
        overtimeBadge.setId("overtimeBadge");
        setVisibleAndManaged(overtimeBadge,false);
        extendFlash=label("+30 s · Przedłużono termin!","extend-flash");
        setVisibleAndManaged(extendFlash,false);
        timeBar=new ProgressBar(1.0);timeBar.setMaxWidth(Double.MAX_VALUE);timeBar.getStyleClass().add("time-bar");
        setVisibleAndManaged(timeBar,a.status()==Status.ACTIVE);
        amount=input(String.valueOf(minimum(a)));amount.setId("bidAmount");amount.setPrefWidth(180);amount.setOnAction(e->placeBid());bidButton=button("Licytuj",this::placeBid);bidButton.setId("bidSubmit");
        quickBids=new FlowPane(8,8);quickBids.setId("quickBids");
        VBox bidControls=new VBox(10,new FlowPane(12,12,amount,bidButton),quickBids);
        User user=gateway.user();
        boolean canBid=a.status()==Status.ACTIVE&&user!=null&&!a.ownerId().equals(user.id());
        setVisibleAndManaged(bidControls,canBid);
        VBox information=new VBox(12,description,Visuals.person(a.ownerId(),"Wystawia: "+a.ownerName()),leader,ending);information.setPrefWidth(330);
        FlowPane figures=new FlowPane(16,8,price,time,extendFlash);figures.setAlignment(Pos.CENTER_LEFT);
        VBox bidding=new VBox(10,figures,timeBar,overtimeBadge,minimum,bidControls);bidding.setPrefWidth(370);
        VBox informationAndBid=new VBox(17,information,bidding);
        informationAndBid.prefWidthProperty().bind(Bindings.createDoubleBinding(() -> {
            double available=content.getWidth()-94;
            return Math.max(230,Math.min(620,available>=526?available-289:available));
        },content.widthProperty()));
        informationAndBid.setMinWidth(0);information.setMinWidth(0);bidding.setMinWidth(0);
        FlowPane details=new FlowPane(24,18,photos.create(a,265,220,img->openPhotoLightbox(img,a.title())),informationAndBid);
        VBox summary=new VBox(14,topMeta,title,details);summary.getStyleClass().addAll("card","detail-card",Visuals.categoryStyle(a.category()));
        outcomeCard=null;
        if(a.status().terminal()) {
            outcomeCard=new VBox(12);
            outcomeCard.setId("outcomeCard");
            outcomeCard.getStyleClass().addAll("card","outcome-card");
            if(a.status()==Status.FINISHED&&user!=null&&user.id().equals(a.winnerId())) outcomeCard.getStyleClass().add("outcome-winner");
            else if(a.status()==Status.FINISHED&&user!=null&&user.id().equals(a.ownerId())&&a.winnerId()!=null) outcomeCard.getStyleClass().add("outcome-seller");
            outcomeCard.getChildren().add(label("Ładowanie podsumowania rozstrzygnięcia…","subtitle"));
            loadOutcomeSummary(a,generation);
        }
        if(!keepHistory) {
            bidChart=new BidChart(a.startingPrice());
            offers=new OfferHistory(gateway,a.auctionId(),MainController::date,bidChart::update);
        }
        FlowPane actions=new FlowPane(12,12);boolean manage=user!=null&&(user.admin()||user.id().equals(a.ownerId()));
        if(a.status()==Status.DRAFT&&manage) { actions.getChildren().add(button("Edytuj szkic",()->draftDialog(selected)));actions.getChildren().add(button(a.photoVersion()==0?"Dodaj zdjęcie":"Zmień zdjęcie",()->choosePhoto(selected)));actions.getChildren().add(button("Opublikuj",()->publish(selected))); }
        boolean canCancel=!a.status().terminal()&&manage&&(user.admin()||a.status()==Status.DRAFT||a.status()==Status.SCHEDULED);
        if(canCancel) { Button cancel=button("Anuluj aukcję",()->cancel(selected));cancel.getStyleClass().add("danger");actions.getChildren().add(cancel); }
        if(a.status()==Status.ACTIVE) {
            boolean pinned = arenaIds.contains(a.auctionId());
            Button pinArena = button(pinned ? "W Arenie ✓ (otwórz)" : "Dodaj do Areny", () -> {
                if (!arenaIds.contains(a.auctionId())) {
                    if (arenaIds.size()>=4) {
                        UUID oldest = arenaIds.iterator().next();
                        arenaIds.remove(oldest);
                    }
                    arenaIds.add(a.auctionId());
                }
                showArena();
            });
            pinArena.getStyleClass().add("secondary");
            actions.getChildren().add(pinArena);
        }
        if(a.status().terminal()) {
            Button preview=button("Podgląd protokołu",()->previewReport(selected));preview.getStyleClass().add("secondary");preview.setId("previewReport");
            actions.getChildren().add(preview);
        }
        Button export=button("Pobierz raport .txt",()->export(selected));export.setDisable(!a.status().terminal());export.setId("exportReport");actions.getChildren().add(export);
        if(a.bidCount()>0) {
            Button exportCsv=button("Oferty .csv",()->exportBidsCsv(selected));exportCsv.getStyleClass().add("secondary");exportCsv.setId("exportBidsCsv");
            actions.getChildren().add(exportCsv);
        }
        if(a.status().terminal()&&user!=null&&user.id().equals(a.ownerId())) {
            Button relist=button("Wystaw ponownie jako szkic",()->draftDialogFromTemplate(selected));
            relist.getStyleClass().add("secondary");relist.setId("relistAuction");
            actions.getChildren().add(relist);
        }
        reportStatus=label(a.status().terminal()?"Raport jest zapisywany automatycznie na serwerze…":"Raport powstanie automatycznie po zakończeniu tej aukcji.","subtitle");
        reportReady=false;lastReport=0;
        if(outcomeCard!=null) content.getChildren().addAll(summary,outcomeCard,bidChart,offers,new VBox(8,actions,reportStatus));
        else content.getChildren().addAll(summary,bidChart,offers,new VBox(8,actions,reportStatus));
        updateAuction(a);offers.refresh();
    }

    private void loadOutcomeSummary(Auction a,int stamp) {
        run(null,()->gateway.request("GET_AUCTION_OUTCOME",Map.of("auctionId",a.auctionId())),data->{
            if(stamp!=generation||outcomeCard==null)return;
            renderOutcomeCard(a,data);
        },()->{
            if(stamp==generation&&outcomeCard!=null) outcomeCard.getChildren().setAll(label("Wynik aukcji został zapisany w bazie danych.","subtitle"));
        });
    }

    private void renderOutcomeCard(Auction a,JsonNode data) {
        User user=gateway.user();
        boolean isWinner=a.status()==Status.FINISHED&&user!=null&&user.id().equals(a.winnerId());
        boolean isOwner=user!=null&&user.id().equals(a.ownerId());
        long uniqueBidders=data.path("uniqueBidders").asLong();
        long extensions=data.path("extensionCount").asLong();
        String ackRaw=data.path("winnerAcknowledgedAt").isTextual()?data.path("winnerAcknowledgedAt").asText():null;
        Instant ackTime=ackRaw==null?null:Instant.parse(ackRaw);

        String headingText;
        String subText;
        if(a.status()==Status.CANCELLED) {
            headingText="Aukcja anulowana";
            subText="Powód: "+(a.cancelReason()==null?"—":a.cancelReason())+". Aukcja nie wyłoniła zwycięzcy.";
        } else if(a.winnerId()==null) {
            headingText=isOwner?"Twoja aukcja zakończyła się bez ofert":"Aukcja zakończona bez ofert";
            subText=isOwner?"Możesz od razu utworzyć nowy szkic na bazie tej aukcji przyciskiem poniżej.":"Żaden uczestnik nie złożył oferty przed upływem terminu.";
        } else if(isWinner) {
            headingText="Gratulacje — wygrałeś tę aukcję!";
            subText="Wygrana w wirtualnych punktach została trwale zapisana w PostgreSQL i ujęta w automatycznym protokole .txt. Wystawiający: "+a.ownerName()+".";
        } else if(isOwner) {
            headingText="Twoja aukcja rozstrzygnięta pomyślnie!";
            subText="Najwyższą ofertę złożył(a) "+a.leaderName()+" (#"+a.leaderId()+"). Poniżej widzisz statystyki licytacji oraz status potwierdzenia wyniku przez zwycięzcę.";
        } else {
            headingText="Protokół rozstrzygnięcia aukcji";
            subText="Zwycięzca: "+a.leaderName()+" (#"+a.leaderId()+") · Końcowa kwota: "+points(a.currentPrice())+".";
        }

        Label heading=label(headingText,"card-title");
        if(isWinner) heading.getStyleClass().add("success");
        Label sub=label(subText,"subtitle");

        FlowPane tiles=new FlowPane(10,10);
        if(a.salePrice()!=null) {
            long growth=a.startingPrice()>0?Math.round((a.salePrice()-a.startingPrice())*100.0/a.startingPrice()):0;
            tiles.getChildren().add(statPill("Cena końcowa",points(a.salePrice()),"accent-mint"));
            tiles.getChildren().add(statPill("Wzrost od startu",(growth>=0?"+":"")+growth+"%","accent-cyan"));
        } else {
            tiles.getChildren().add(statPill("Cena wywoławcza",points(a.startingPrice()),"accent-cyan"));
        }
        tiles.getChildren().add(statPill("Oferty",String.valueOf(a.bidCount()),"accent-violet"));
        tiles.getChildren().add(statPill("Uczestnicy",String.valueOf(uniqueBidders),"accent-amber"));
        tiles.getChildren().add(statPill("Przedłużenia +30 s",String.valueOf(extensions),"accent-pink"));

        VBox box=new VBox(10,heading,sub,tiles);
        if(a.status()==Status.FINISHED&&a.winnerId()!=null&&(isWinner||isOwner)) {
            if(ackTime!=null) {
                Label ack=label((isWinner?"Potwierdziłeś odbiór wyniku: ":"Zwycięzca potwierdził odbiór wyniku: ")+date(ackTime),"badge-leading");
                box.getChildren().add(ack);
            } else if(isWinner) {
                Button confirmWin=button("Potwierdź odbiór wyniku",()->run(null,()->gateway.acknowledgeWin(user.id(),a.auctionId()),ok->{
                    message("Potwierdzono odbiór wyniku aukcji #"+a.auctionNumber()+".",false);
                    loadOutcomeSummary(a,generation);
                }));
                box.getChildren().add(new HBox(10,confirmWin,label("Zapisze trwałe potwierdzenie widoczne dla wystawiającego.","subtitle")));
            } else {
                box.getChildren().add(label("Status: oczekuje na odczytanie powiadomienia przez zwycięzcę.","badge-hot"));
            }
        }
        outcomeCard.getChildren().setAll(box);
    }

    private void openPhotoLightbox(Image image,String title) {
        Dialog<ButtonType> d=dialog("Podgląd zdjęcia • "+title);
        ButtonType closeBtn=new ButtonType("Zamknij",ButtonBar.ButtonData.CANCEL_CLOSE);
        d.getDialogPane().getButtonTypes().add(closeBtn);
        ((Button)d.getDialogPane().lookupButton(closeBtn)).getStyleClass().add("secondary");
        ImageView view=new ImageView(image);
        view.setPreserveRatio(true);
        double maxW=Math.max(420,stage.getWidth()-160),maxH=Math.max(320,stage.getHeight()-200);
        view.setFitWidth(Math.min(image.getWidth(),maxW));
        view.setFitHeight(Math.min(image.getHeight(),maxH));
        StackPane wrap=new StackPane(view);
        wrap.getStyleClass().add("photo-panel");
        wrap.setPadding(new Insets(12));
        d.getDialogPane().setContent(wrap);
        d.showAndWait();
    }

    private void previewReport(Auction a) {
        if(a==null)return;
        message("Pobieranie podglądu protokołu…",false);
        run(null,()->gateway.exportText(a.auctionId()),text->{
            message("",false);
            Dialog<ButtonType> d=dialog("Protokół aukcji #"+a.auctionNumber());
            ButtonType saveType=new ButtonType("Zapisz jako .txt",ButtonBar.ButtonData.OTHER);
            ButtonType copyType=new ButtonType("Kopiuj treść",ButtonBar.ButtonData.OTHER);
            ButtonType closeType=new ButtonType("Zamknij",ButtonBar.ButtonData.CANCEL_CLOSE);
            d.getDialogPane().getButtonTypes().addAll(copyType,saveType,closeType);
            ((Button)d.getDialogPane().lookupButton(closeType)).getStyleClass().add("secondary");
            ((Button)d.getDialogPane().lookupButton(copyType)).getStyleClass().add("secondary");
            TextArea area=new TextArea(text);
            area.setEditable(false);area.setWrapText(false);
            area.getStyleClass().add("report-preview-area");
            area.setPrefSize(660,Math.clamp(stage.getHeight()-240,220,420));
            d.getDialogPane().setContent(area);
            d.getDialogPane().lookupButton(copyType).addEventFilter(javafx.event.ActionEvent.ACTION,e->{
                e.consume();
                var clip=new javafx.scene.input.ClipboardContent();clip.putString(text);
                javafx.scene.input.Clipboard.getSystemClipboard().setContent(clip);
                message("Skopiowano treść protokołu do schowka.",false);
            });
            d.getDialogPane().lookupButton(saveType).addEventFilter(javafx.event.ActionEvent.ACTION,e->{
                e.consume();
                d.close();
                export(a);
            });
            d.showAndWait();
        });
    }

    private void draftDialogFromTemplate(Auction source) {
        draftDialog(source,true);
    }
    private void refreshQuickBids(Auction a) {
        if(quickBids==null)return;
        quickBids.getChildren().clear();
        if(a.status()!=Status.ACTIVE)return;
        long min=minimum(a),inc=a.minIncrement();
        long[] steps={0,inc,inc*2,inc*5};
        String[] labels={"Min","+1×","+2×","+5×"};
        for(int i=0;i<steps.length;i++) {
            long target;
            try { target=Math.addExact(min,steps[i]); } catch(ArithmeticException e) { continue; }
            if(target>1_000_000_000_000L) continue;
            long val=target;
            String caption=i==0?"Min ("+points(val)+")":labels[i]+" ("+points(val)+")";
            Button chip=button(caption,()->{
                amount.setText(String.valueOf(val));
                bidButton.requestFocus();
            });
            chip.getStyleClass().addAll("secondary","quick-bid");
            quickBids.getChildren().add(chip);
        }
    }
    private void updateLiveTimingVisuals(Auction a) {
        if(time==null||timeBar==null||overtimeBadge==null)return;
        time.getStyleClass().removeAll("timer-overtime","timer-critical");
        timeBar.getStyleClass().removeAll("bar-overtime","bar-critical");
        if(a.status()!=Status.ACTIVE||a.endAt()==null) {
            setVisibleAndManaged(timeBar,false);
            setVisibleAndManaged(overtimeBadge,false);
            return;
        }
        long left=secondsLeft(a.endAt());
        setVisibleAndManaged(timeBar,true);
        boolean overtime=left>0&&left<60;
        boolean critical=left>0&&left<=15;
        setVisibleAndManaged(overtimeBadge,overtime);
        if(critical) {
            time.getStyleClass().add("timer-critical");
            timeBar.getStyleClass().add("bar-critical");
            timeBar.setProgress(Math.clamp(left/60.0,0.0,1.0));
        } else if(overtime) {
            time.getStyleClass().add("timer-overtime");
            timeBar.getStyleClass().add("bar-overtime");
            timeBar.setProgress(Math.clamp(left/60.0,0.0,1.0));
        } else {
            double total=Math.max(60.0,a.durationSeconds());
            timeBar.setProgress(Math.clamp(left/total,0.0,1.0));
        }
    }
    private void triggerExtensionFlash() {
        if(extendFlash==null)return;
        setVisibleAndManaged(extendFlash,true);
        pulse(extendFlash);
        if(flashHide!=null) flashHide.stop();
        flashHide=new PauseTransition(Duration.seconds(4));
        flashHide.setOnFinished(e->setVisibleAndManaged(extendFlash,false));
        flashHide.play();
    }
    private static void pulse(Node node) {
        ScaleTransition st=new ScaleTransition(Duration.millis(150),node);
        st.setFromX(1.0);st.setFromY(1.0);st.setToX(1.08);st.setToY(1.08);
        st.setAutoReverse(true);st.setCycleCount(2);st.play();
    }
    private static String watchersText(int count) {
        if(count<=0) return "Ogląda: 1 osoba";
        if(count==1) return "Ogląda: 1 osoba";
        int mod100=count%100,mod10=count%10;
        if(mod10>=2&&mod10<=4&&(mod100<12||mod100>14)) return "Ogląda: "+count+" osoby";
        return "Ogląda: "+count+" osób";
    }
    private void refreshReport() {
        if(reportLoading||selected==null||!gateway.online())return;UUID auction=selected.auctionId();reportLoading=true;lastReport=System.nanoTime();
        run(null,()->gateway.request("GET_REPORT_STATUS",Map.of("auctionId",auction)),r->{reportLoading=false;if(selected!=null&&selected.auctionId().equals(auction)&&r.path("ready").asBoolean()){reportReady=true;reportStatus.setText("Raport zapisany automatycznie: "+r.path("filename").asText());}},()->reportLoading=false);
    }
    private void updateAuction(Auction a) {
        if(selected!=null&&a.version()<selected.version())return;Auction old=selected;selected=a;
        if(old!=null&&old.status()!=a.status()) { renderDetail(a);return; }
        price.setText(points(a.currentPrice()==null?a.startingPrice():a.currentPrice()));status.setText(categoryName(a.category())+" • "+statusName(a.status()));
        minimum.setText(a.status()==Status.ACTIVE?"Minimalna oferta: "+points(minimum(a)):"Cena początkowa: "+points(a.startingPrice())+" • przebicie: "+points(a.minIncrement()));
        if(a.status()==Status.CANCELLED)leader.setText("Anulowano: "+a.cancelReason()+". Brak zwycięzcy.");
        else if(a.status()==Status.FINISHED)leader.setText(a.leaderId()==null?"Aukcja zakończona bez ofert.":"Zwycięzca: "+a.leaderName()+" • "+points(a.currentPrice()));
        else if(gateway.user()!=null&&a.ownerId().equals(gateway.user().id()))leader.setText("To Twoja aukcja — możesz obserwować, ale nie możesz jej licytować.");
        else leader.setText(a.leaderId()==null?"Pierwsza oferta może być równa cenie początkowej.":gateway.user()!=null&&a.leaderId().equals(gateway.user().id())?"Prowadzisz w tej aukcji.":"Prowadzi: "+a.leaderName());
        ending.setText("Termin: "+date(a.endAt())+" • Europe/Warsaw • "+offersCount(a.bidCount()));
        refreshQuickBids(a);
        updateLiveTimingVisuals(a);
        boolean extended=old!=null&&old.endAt()!=null&&a.endAt()!=null&&a.endAt().isAfter(old.endAt());
        if(extended) {
            message("Czas przedłużony. Nowy termin: "+date(a.endAt()),false);
            triggerExtensionFlash();
            sounds.playExtend();
        }
        leader.setGraphic(a.leaderId()==null||a.status()==Status.CANCELLED?null:Visuals.avatar(a.leaderId(),30));
        if(old!=null&&old.bidCount()!=a.bidCount()) {
            User viewer=gateway.user();
            if(amount.getText().equals(String.valueOf(minimum(old)))||viewer!=null&&viewer.id().equals(a.leaderId()))amount.setText(String.valueOf(minimum(a)));
            pulse(price);
            if(!extended) sounds.playBid();
            offers.refresh();
        }
    }
    private void placeBid() {
        if(bidAwaiting||selected==null)return;long value;try{value=Long.parseLong(amount.getText().strip());}catch(Exception e){message("Wpisz całkowitą liczbę punktów.",true);return;}
        UUID id=selected.auctionId();bidAwaiting=true;message("Oferta wysłana — oczekiwanie na potwierdzenie…",false);
        run(bidButton,()->gateway.bid(id,value),receipt->{bidAwaiting=false;if(selected!=null&&selected.auctionId().equals(id))updateAuction(receipt.auction());message("Oferta przyjęta: "+points(receipt.amount())+". Zapis potwierdzony przez serwer.",false);},()->bidAwaiting=false);
    }
    private void draftDialog(Auction existing) {
        draftDialog(existing,false);
    }
    private void draftDialog(Auction existing,boolean createCopy) {
        boolean editing=existing!=null&&!createCopy;
        Dialog<ButtonType> dialog=dialog(editing?"Edytuj szkic":"Nowa aukcja");
        ButtonType saveButton=new ButtonType("Zapisz szkic",ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelButton=new ButtonType("Anuluj",ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(cancelButton,saveButton);
        ((Button)dialog.getDialogPane().lookupButton(cancelButton)).getStyleClass().add("secondary");
        TextField title=input(existing==null?"":existing.title());title.setId("draftTitle");TextArea description=new TextArea(existing==null?"":existing.description());description.setId("draftDescription");description.setPrefRowCount(3);description.setWrapText(true);
        ComboBox<String> cat=new ComboBox<>();cat.getItems().addAll(CATEGORY_NAMES);cat.getSelectionModel().select(existing==null?0:CATEGORY_CODES.indexOf(existing.category()));
        TextField startPrice=input(existing==null?"100":""+existing.startingPrice()),increment=input(existing==null?"10":""+existing.minIncrement()),duration=input(existing==null?"5":new java.math.BigDecimal(existing.durationSeconds()).divide(java.math.BigDecimal.valueOf(60),2,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
        CheckBox now=new CheckBox("Rozpocznij od razu po publikacji");now.setSelected(!editing||existing.startAt()==null);
        startPrice.setId("draftPrice");increment.setId("draftIncrement");duration.setId("draftDuration");
        ZonedDateTime initial=!editing||existing.startAt()==null?ZonedDateTime.now(ZONE).plusMinutes(5):existing.startAt().atZone(ZONE);DatePicker date=new DatePicker(initial.toLocalDate());TextField hour=input(initial.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")));
        date.disableProperty().bind(now.selectedProperty());hour.disableProperty().bind(now.selectedProperty());
        VBox form=new VBox(12,label("Po zapisaniu szkicu dodaj zdjęcie przed publikacją.","subtitle"),labelled("Tytuł",title),labelled("Opis",description),labelled("Kategoria",cat),new FlowPane(12,12,labelled("Cena początkowa (pkt)",startPrice),labelled("Minimalne przebicie (pkt)",increment)),labelled("Czas trwania (minuty, 1–10080)",duration),now,new FlowPane(12,12,labelled("Data początku • Europe/Warsaw",date),labelled("Godzina HH:mm",hour)));
        ScrollPane pane=new ScrollPane(form);pane.setFitToWidth(true);pane.setPrefViewportHeight(490);dialog.getDialogPane().setContent(pane);dialog.getDialogPane().setPrefWidth(620);
        dialog.showAndWait().filter(b->b.getButtonData()==ButtonBar.ButtonData.OK_DONE).ifPresent(b->{
            try {
                Instant start=null;if(!now.isSelected()) { LocalDateTime local=LocalDateTime.of(date.getValue(),LocalTime.parse(hour.getText()));var offsets=ZONE.getRules().getValidOffsets(local);if(offsets.size()!=1)throw new IllegalArgumentException("Godzina nie istnieje lub jest niejednoznaczna przez zmianę czasu. Wybierz inną.");start=local.toInstant(offsets.getFirst()); }
                long seconds=new java.math.BigDecimal(duration.getText().replace(',','.')).multiply(java.math.BigDecimal.valueOf(60)).longValueExact();
                Draft draft=new Draft(editing?existing.auctionId():null,editing?existing.version():0,title.getText(),description.getText(),CATEGORY_CODES.get(cat.getSelectionModel().getSelectedIndex()),Long.parseLong(startPrice.getText()),Long.parseLong(increment.getText()),start,seconds);
                run(null,()->Json.read(gateway.request(editing?"UPDATE_DRAFT":"CREATE_DRAFT",draft),Auction.class),saved->{message("Zapisano szkic. Sprawdź warunki przed publikacją.",false);openAuction(saved.auctionId());});
            }catch(Exception e){message(e.getMessage()==null?"Sprawdź kwoty, datę i czas trwania.":e.getMessage(),true);}
        });
    }
    private void choosePhoto(Auction a) {
        FileChooser chooser=new FileChooser();chooser.setTitle("Zdjęcie przedmiotu • JPG lub PNG do 2 MB");chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Zdjęcia JPG i PNG","*.jpg","*.jpeg","*.png"));File file=chooser.showOpenDialog(stage);if(file==null)return;
        run(null,()->{if(java.nio.file.Files.size(file.toPath())>2*1024*1024)throw new java.io.IOException("Wybierz zdjęcie do 2 MB. Zmniejsz rozdzielczość większego pliku.");return PhotoTransfer.upload(gateway::request,a,java.nio.file.Files.readAllBytes(file.toPath()));},saved->{renderDetail(saved);message("Zdjęcie zapisano na serwerze i przypisano do aukcji.",false);});
    }
    private void publish(Auction a) {
        if(a.photoVersion()==0){message("Najpierw dodaj zdjęcie przedmiotu.",true);choosePhoto(a);return;}
        if(!confirm("Opublikować aukcję „"+a.title()+"”?","Cena: "+points(a.startingPrice())+"\nPrzebicie: "+points(a.minIncrement())+"\nCzas: "+a.durationSeconds()+" s\nPoczątek: "+(a.startAt()==null?"od razu":date(a.startAt()))+"\nPo publikacji warunki pozostaną niezmienne."))return;
        run(null,()->Json.read(gateway.request("PUBLISH_AUCTION",new Publish(a.auctionId(),a.version())),Auction.class),saved->{renderDetail(saved);message("Aukcja została opublikowana.",false);});
    }
    private void cancel(Auction a) {
        TextInputDialog dialog=new TextInputDialog();prepareDialog(dialog,"Anulowanie aukcji");dialog.setHeaderText(a.title());dialog.setContentText("Powód");
        localizeButtons(dialog.getDialogPane(),"Kontynuuj","Anuluj");
        dialog.showAndWait().ifPresent(reason->{if(confirm("Anulować aukcję „"+a.title()+"”?",reason))run(null,()->Json.read(gateway.request("CANCEL_AUCTION",new Cancel(a.auctionId(),reason)),Auction.class),this::renderDetail);});
    }
    private void export(Auction a) {
        FileChooser chooser=new FileChooser();chooser.setTitle("Zapisz wynik aukcji");chooser.setInitialFileName("aukcja-"+a.auctionNumber()+".txt");chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Raport tekstowy","*.txt"));File file=chooser.showSaveDialog(stage);
        if(file!=null)run(null,()->{gateway.export(a.auctionId(),file.toPath());return file;},saved->message("Raport zapisany i sprawdzony: "+saved.getName(),false));
    }
    @FXML private void administration() {
        if(gateway.user()==null||!gateway.user().admin())return;
        stopArena();
        gateway.unsubscribeCurrent();
        generation++;view="admin";selected=null;countdowns.clear();content.getChildren().clear();
        screenTitle.setText("Administracja");stopLookbook();selectNav(adminNav);message("",false);
        Button state=button("Stan serwera",this::serverStats);
        Button auctionsTab=button("Aukcje",this::adminAuctions);auctionsTab.setId("adminAuctions");
        Button accounts=button("Konta",this::users);accounts.setId("adminAccounts");
        Button auditTab=button("Audyt",this::adminAudit);auditTab.setId("adminAudit");
        Button logs=button("Logi klienta i serwera",this::logs);logs.setId("adminLogs");
        Button create=button("+ Utwórz konto",this::createUser);create.setId("adminCreate");
        FlowPane tabs=new FlowPane(10,10,state,auctionsTab,accounts,auditTab,logs,create);
        tabs.getStyleClass().add("admin-tabs");
        for (Button tab:List.of(state,auctionsTab,accounts,auditTab,logs)) tab.getStyleClass().add("admin-tab");
        state.setUserData("admin-stats");auctionsTab.setUserData("admin-auctions");accounts.setUserData("admin-users");auditTab.setUserData("admin-audit");logs.setUserData("admin-logs");
        content.getChildren().add(tabs);
        scroll.setVvalue(0);
        serverStats();
    }

    private void serverStats() {
        generation++;view="admin-stats";
        monitor=new ServerMonitor(gateway,MainController::date);
        adminBody(monitor);
        monitor.refresh();
    }

    private void adminAuctions() {
        generation++;view="admin-auctions";
        var table=DataTables.<Auction>table("adminAuctionTable","Brak aukcji pasujących do filtrów.",380);
        var num=DataTables.column(table,"Nr",62,Auction::auctionNumber);
        DataTables.format(num,n->"#"+n);
        DataTables.column(table,"Tytuł",220,Auction::title);
        DataTables.column(table,"Stan",118,a->statusName(a.status()));
        DataTables.column(table,"Wystawiający",160,Auction::ownerName);
        DataTables.format(DataTables.column(table,"Cena",110,a->a.currentPrice()==null?a.startingPrice():a.currentPrice()),MainController::points);
        DataTables.column(table,"Oferty",70,Auction::bidCount);
        DataTables.format(DataTables.column(table,"Termin",155,Auction::endAt),MainController::date);
        table.getColumns().forEach(c->c.setSortable(false));

        TextField query=field("Szukaj tytułu…");
        ComboBox<String> cat=new ComboBox<>();cat.getItems().add("Wszystkie kategorie");cat.getItems().addAll(CATEGORY_NAMES);cat.getSelectionModel().selectFirst();
        Button open=button("Otwórz aukcję",()->{Auction chosen=table.getSelectionModel().getSelectedItem();if(chosen!=null)openAuction(chosen.auctionId());});
        open.getStyleClass().add("secondary");
        open.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        Button raceBtn=button("⚡ Symuluj wyścig (2 wątki)",null);
        raceBtn.setId("adminSimulateRace");
        raceBtn.disableProperty().bind(Bindings.createBooleanBinding(()->{
            Auction chosen=table.getSelectionModel().getSelectedItem();
            return chosen==null||chosen.status()!=Status.ACTIVE;
        },table.getSelectionModel().selectedItemProperty()));
        Button exportCsvBtn=button("Eksportuj CSV",()->{
            int catIdx=cat.getSelectionModel().getSelectedIndex();
            String catCode=catIdx<=0?"":CATEGORY_CODES.get(catIdx-1);
            exportCatalogCsv("admin_all",query.getText().strip(),catCode);
        });
        exportCsvBtn.getStyleClass().add("secondary");
        Button cancelBtn=button("Anuluj wybraną",null);
        cancelBtn.getStyleClass().add("danger");
        cancelBtn.disableProperty().bind(Bindings.createBooleanBinding(()->{
            Auction chosen=table.getSelectionModel().getSelectedItem();
            return chosen==null||chosen.status().terminal();
        },table.getSelectionModel().selectedItemProperty()));

        Button prev=button("‹ Poprzednia",null),next=button("Następna ›",null);
        prev.getStyleClass().add("secondary");next.getStyleClass().add("secondary");
        Label range=label("","subtitle");
        Deque<Integer> prevOffsets=new ArrayDeque<>();
        int[] stateOffset={0,0};
        boolean[] hasMoreFlag={false};
        int stamp=generation;
        Runnable[] loader=new Runnable[1];
        loader[0]=()->{
            int catIdx=cat.getSelectionModel().getSelectedIndex();
            String catCode=catIdx<=0?"":CATEGORY_CODES.get(catIdx-1);
            int off=stateOffset[0];
            run(null,()->gateway.request("LIST_AUCTIONS",Map.of("view","admin_all","query",query.getText().strip(),"category",catCode,"sort","NEWEST","offset",off,"pageSize",20)),res->{
                if(stamp!=generation)return;
                var items=res.path("items").valueStream().map(n->Json.read(n,Auction.class)).toList();
                table.getItems().setAll(items);
                hasMoreFlag[0]=res.path("hasMore").asBoolean();
                stateOffset[1]=res.path("nextOffset").asInt();
                prev.setDisable(prevOffsets.isEmpty());
                next.setDisable(!hasMoreFlag[0]);
                range.setText(items.isEmpty()?"":"Wiersze "+(off+1)+"–"+(off+items.size()));
            });
        };
        prev.setOnAction(e->{if(!prevOffsets.isEmpty()){stateOffset[0]=prevOffsets.pop();loader[0].run();}});
        next.setOnAction(e->{if(hasMoreFlag[0]){prevOffsets.push(stateOffset[0]);stateOffset[0]=stateOffset[1];loader[0].run();}});
        Runnable reset=()->{prevOffsets.clear();stateOffset[0]=0;loader[0].run();};
        Button filter=button("Filtruj",reset);filter.getStyleClass().add("secondary");
        query.setOnAction(e->filter.fire());cat.setOnAction(e->reset.run());
        cancelBtn.setOnAction(e->{
            Auction chosen=table.getSelectionModel().getSelectedItem();
            if(chosen==null||chosen.status().terminal())return;
            TextInputDialog dialog=new TextInputDialog();prepareDialog(dialog,"Anulowanie aukcji");dialog.setHeaderText(chosen.title());dialog.setContentText("Powód");
            localizeButtons(dialog.getDialogPane(),"Kontynuuj","Anuluj");
            dialog.showAndWait().ifPresent(reason->{
                if(confirm("Anulować aukcję „"+chosen.title()+"”?",reason)) {
                    run(null,()->gateway.request("CANCEL_AUCTION",new Cancel(chosen.auctionId(),reason)),r->{message("Anulowano aukcję #"+chosen.auctionNumber()+".",false);loader[0].run();});
                }
            });
        });
        raceBtn.setOnAction(e->{
            Auction chosen=table.getSelectionModel().getSelectedItem();
            if(chosen==null||chosen.status()!=Status.ACTIVE)return;
            message("Uruchamianie wyścigu 2 równoczesnych wątków na aukcji #"+chosen.auctionNumber()+"…",false);
            run(raceBtn,()->gateway.request("ADMIN_SIMULATE_RACE",Map.of("auctionId",chosen.auctionId())),res->{
                message("Symulacja wyścigu zakończona ("+res.path("durationMs").asLong()+" ms): przyjęto "+res.path("acceptedCount").asLong()+", odrzucono "+res.path("rejectedCount").asLong()+".",false);
                loader[0].run();
                showRaceResultDialog(res);
            });
        });
        HBox nav=new HBox(10,prev,next,range);nav.setAlignment(Pos.CENTER_LEFT);
        adminBody(new FlowPane(10,10,query,cat,filter),table,nav,new FlowPane(10,10,open,raceBtn,exportCsvBtn,cancelBtn));
        reset.run();
    }

    private void showRaceResultDialog(JsonNode res) {
        Dialog<ButtonType> d=dialog("Wynik symulacji wyścigu współbieżnego");
        ButtonType openType=new ButtonType("Otwórz aukcję",ButtonBar.ButtonData.OTHER);
        ButtonType closeType=new ButtonType("Zamknij",ButtonBar.ButtonData.CANCEL_CLOSE);
        d.getDialogPane().getButtonTypes().addAll(openType,closeType);
        ((Button)d.getDialogPane().lookupButton(closeType)).getStyleClass().add("secondary");

        long num=res.path("auctionNumber").asLong();
        String title=res.path("title").asText();
        long contested=res.path("contestedAmount").asLong();
        long totalMs=res.path("durationMs").asLong();
        long accepted=res.path("acceptedCount").asLong();
        long rejected=res.path("rejectedCount").asLong();

        Label summary=label("Aukcja #"+num+" · "+title+"\nDwa wątki wirtualne (CountDownLatch) wysłały identyczną ofertę "+points(contested)+" w tej samej chwili. Łączny czas: "+totalMs+" ms.","subtitle");
        HBox cardsRow=new HBox(12);
        for (JsonNode t : res.path("threads")) {
            boolean ok=t.path("ok").asBoolean();
            Label heading=label(t.path("label").asText()+" — "+(ok?"PRZYJĘTA":"ODRZUCONA"),"card-title");
            Label meta=label(t.path("bidder").asText()+" · Thread #"+t.path("threadId").asLong()+(t.path("virtual").asBoolean()?" (wirtualny)":" (platformowy)")+" · "+t.path("durationMs").asLong()+" ms","card-caption");
            Label detail=label("Kod: "+t.path("code").asText()+"\n"+t.path("message").asText(),"subtitle");
            VBox card=new VBox(6,heading,meta,detail);
            card.getStyleClass().addAll("race-card",ok?"race-accepted":"race-rejected");
            card.setPrefWidth(280);
            HBox.setHgrow(card,Priority.ALWAYS);
            cardsRow.getChildren().add(card);
        }
        Label invariant=label("Weryfikacja synchronizacji: przyjęto "+accepted+", odrzucono "+rejected+" — blokada aukcji (ReentrantLock) i transakcja PostgreSQL zapewniły brak duplikatu.",
            accepted==1&&rejected==1?"badge-leading":"badge-outbid");
        VBox body=new VBox(12,summary,cardsRow,invariant);
        d.getDialogPane().setPrefWidth(620);
        d.getDialogPane().setContent(body);
        UUID auctionId=UUID.fromString(res.path("auctionId").asText());
        d.getDialogPane().lookupButton(openType).addEventFilter(javafx.event.ActionEvent.ACTION,ev->{
            ev.consume();
            d.close();
            openAuction(auctionId);
        });
        d.showAndWait();
    }

    private void adminAudit() {
        generation++;view="admin-audit";
        var table=DataTables.<JsonNode>table("adminAuditTable","Brak wpisów audytu.",400);
        DataTables.format(DataTables.column(table,"Czas (Europe/Warsaw)",174,n->logInstant(n,"occurredAt")),MainController::logDate);
        DataTables.column(table,"Obszar",105,n->n.path("source").asText().equals("AUCTION")?"Aukcja":"Konto");
        DataTables.column(table,"Zdarzenie",165,n->n.path("action").asText());
        DataTables.column(table,"Aktor",155,n->n.path("actor").asText());
        DataTables.column(table,"Szczegóły",310,n->n.path("summary").asText());
        table.getColumns().forEach(c->c.setSortable(false));

        ComboBox<String> source=new ComboBox<>();
        source.getItems().addAll("Cały audyt","Tylko aukcje","Tylko konta i bezpieczeństwo");
        source.getSelectionModel().selectFirst();
        Button prev=button("‹ Poprzednia",null),next=button("Następna ›",null);
        prev.getStyleClass().add("secondary");next.getStyleClass().add("secondary");
        Label range=label("","subtitle");
        Deque<Integer> prevOffsets=new ArrayDeque<>();
        int[] stateOffset={0,0};
        boolean[] hasMoreFlag={false};
        int stamp=generation;
        Runnable[] loader=new Runnable[1];
        loader[0]=()->{
            String src=switch(source.getSelectionModel().getSelectedIndex()){case 1->"AUCTION";case 2->"SECURITY";default->"";};
            int off=stateOffset[0];
            run(null,()->gateway.request("ADMIN_GET_AUDIT",Map.of("source",src,"offset",off,"pageSize",20)),res->{
                if(stamp!=generation)return;
                var items=res.path("items").valueStream().toList();
                table.getItems().setAll(items);
                hasMoreFlag[0]=res.path("hasMore").asBoolean();
                stateOffset[1]=res.path("nextOffset").asInt();
                prev.setDisable(prevOffsets.isEmpty());
                next.setDisable(!hasMoreFlag[0]);
                range.setText(items.isEmpty()?"":"Wiersze "+(off+1)+"–"+(off+items.size()));
            });
        };
        prev.setOnAction(e->{if(!prevOffsets.isEmpty()){stateOffset[0]=prevOffsets.pop();loader[0].run();}});
        next.setOnAction(e->{if(hasMoreFlag[0]){prevOffsets.push(stateOffset[0]);stateOffset[0]=stateOffset[1];loader[0].run();}});
        Runnable reset=()->{prevOffsets.clear();stateOffset[0]=0;loader[0].run();};
        Button refreshBtn=button("Odśwież",reset);refreshBtn.getStyleClass().add("secondary");
        source.setOnAction(e->reset.run());
        HBox nav=new HBox(10,prev,next,range);nav.setAlignment(Pos.CENTER_LEFT);
        adminBody(label("Transakcyjny audyt biznesowy (auction_event oraz security_audit) z bazy PostgreSQL.","subtitle"),new FlowPane(10,10,source,refreshBtn),table,nav);
        reset.run();
    }

    private void adminBody(Node... nodes) {
        FlowPane tabs=(FlowPane)content.getChildren().getFirst();
        tabs.getChildren().forEach(tab->tab.pseudoClassStateChanged(SELECTED_NAV,view.equals(tab.getUserData())));
        while(content.getChildren().size()>1)content.getChildren().removeLast();
        content.getChildren().addAll(nodes);
    }

    private void users() {
        generation++;view="admin-users";
        var table=DataTables.<User>table("accountTable","Brak kont pasujących do wyszukiwania.",380);
        var id=DataTables.column(table,"Nr",64,User::id);
        DataTables.format(id,n->"#"+n);
        var login=DataTables.column(table,"Login",170,User::login);
        var name=DataTables.column(table,"Nazwa wyświetlana",230,User::displayName);
        var role=DataTables.column(table,"Rola",130,u->u.admin()?"Administrator":"Użytkownik");
        var state=DataTables.column(table,"Stan",130,u->u.enabled()?"Aktywne":"Zablokowane");
        var page=new AdminTable<>(gateway,"ADMIN_LIST_USERS",table,n->Json.read(n,User.class),
            Map.of(id,"ID",login,"LOGIN",name,"NAME",role,"ROLE",state,"ENABLED"),id,false);
        TextField query=field("Szukaj loginu…");query.setAccessibleText("Szukaj loginu");
        Button filter=button("Szukaj",()->page.search(Map.of("query",query.getText().strip())));
        filter.getStyleClass().add("secondary");
        query.setOnAction(event->filter.fire());
        Button toggle=button("Zablokuj / odblokuj konto",()->{
            User chosen=table.getSelectionModel().getSelectedItem();
            if(chosen==null)return;
            TextInputDialog reason=new TextInputDialog();
            prepareDialog(reason,chosen.enabled()?"Blokada konta":"Odblokowanie konta");
            reason.setHeaderText(chosen.login());
            reason.setContentText("Powód");
            localizeButtons(reason.getDialogPane(),"Kontynuuj","Anuluj");
            reason.showAndWait().ifPresent(text->{
                if(confirm("Zmienić stan konta „"+chosen.login()+"”?",text)) {
                    run(null,()->gateway.request("ADMIN_SET_USER_STATUS",new UserStatus(chosen.id(),!chosen.enabled(),text)),result->page.reload());
                }
            });
        });
        toggle.getStyleClass().add("secondary");
        toggle.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        adminBody(new FlowPane(10,10,query,filter),page,toggle);
        page.search(Map.of());
    }

    private void createUser() {
        Dialog<ButtonType> d=dialog("Utwórz konto");
        DialogPane pane=d.getDialogPane();
        pane.getStyleClass().add("account-dialog");
        pane.setPrefWidth(490);
        VBox heading=new VBox(5,label("Nowe konto","card-title"),
            label("Ustaw dane logowania i poziom dostępu.","subtitle"));
        heading.getStyleClass().add("account-dialog-heading");
        pane.setHeader(heading);
        ButtonType save=new ButtonType("Utwórz konto",ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel=new ButtonType("Anuluj",ButtonBar.ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(cancel,save);
        Button submit=(Button)pane.lookupButton(save),dismiss=(Button)pane.lookupButton(cancel);
        dismiss.getStyleClass().add("secondary");

        TextField login=field("np. anna.nowak"),display=field("Imię i nazwisko lub pseudonim");
        login.setId("accountLogin");display.setId("accountDisplay");
        PasswordInput password=new PasswordInput("accountPassword","12–128 znaków");
        ComboBox<String> role=new ComboBox<>();
        role.getItems().addAll("Użytkownik","Administrator");
        role.getSelectionModel().selectFirst();role.setMaxWidth(Double.MAX_VALUE);role.setId("accountRole");
        Label hint=label("Może wystawiać aukcje i licytować.","subtitle");
        role.getSelectionModel().selectedIndexProperty().addListener((o,old,index)->hint.setText(index.intValue()==0
            ?"Może wystawiać aukcje i licytować.":"Ma również dostęp do kont, logów i stanu serwera."));
        Label feedback=label("","error");feedback.setId("accountError");
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        VBox fields=new VBox(13,labelled("Login",login),labelled("Nazwa wyświetlana",display),
            labelledPassword("Hasło",password),new VBox(5,labelled("Rola",role),hint));
        ScrollPane formScroll=new ScrollPane(fields);
        formScroll.setFitToWidth(true);formScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        formScroll.setPrefViewportHeight(Math.clamp(stage.getHeight()-240,160,294));
        formScroll.getStyleClass().add("account-form-scroll");
        pane.setContent(new VBox(9,formScroll,feedback));
        d.setOnShown(event->login.requestFocus());
        d.setOnCloseRequest(event->{if(fields.isDisabled())event.consume();});
        submit.addEventFilter(javafx.event.ActionEvent.ACTION,event->{
            event.consume();
            String handle=login.getText().strip(),name=display.getText().strip(),secret=password.getText();
            if(!handle.matches("[A-Za-z0-9._-]{3,32}")) {
                feedback.setText("Login musi mieć 3–32 znaki. Użyj liter bez polskich znaków, cyfr, kropki, myślnika lub podkreślenia.");
                login.requestFocus();return;
            }
            if(name.length()<2||name.length()>50) {
                feedback.setText("Nazwa wyświetlana musi mieć 2–50 znaków.");
                display.requestFocus();return;
            }
            if(secret.length()<12||secret.length()>128) {
                feedback.setText("Hasło musi mieć 12–128 znaków.");
                password.editingField().requestFocus();return;
            }
            NewUser input=new NewUser(handle,name,secret,role.getSelectionModel().getSelectedIndex()==0?"USER":"ADMIN");
            feedback.setText("");fields.setDisable(true);submit.setDisable(true);dismiss.setDisable(true);
            submit.setText("Tworzę konto…");
            gateway.submit(()->gateway.request("ADMIN_CREATE_USER",input),(result,error)->Platform.runLater(()->{
                fields.setDisable(false);submit.setDisable(false);dismiss.setDisable(false);
                submit.setText(save.getText());
                if(error!=null) {
                    feedback.setText(error.getMessage()==null?"Nie można utworzyć konta.":error.getMessage());
                    return;
                }
                password.clear();d.close();
                if(gateway.user()!=null&&gateway.user().admin()&&view.startsWith("admin")) {
                    users();message("Utworzono konto "+result.path("login").asText(handle)+".",false);
                }
            }));
        });
        d.show();
    }

    private void logs() {
        generation++;view="admin-logs";
        ComboBox<String> origin=new ComboBox<>(),level=new ComboBox<>();
        origin.getItems().addAll("Wszystkie źródła","CLIENT","SERVER");origin.getSelectionModel().selectFirst();
        level.getItems().addAll("Wszystkie poziomy","INFO","WARN","ERROR");level.getSelectionModel().selectFirst();
        TextField user=field("np. 12"),auction=field("Identyfikator UUID"),from=field("np. 2026-11-10T12:00:00Z"),to=field("Opcjonalnie");
        user.setPrefColumnCount(7);auction.setPrefColumnCount(14);from.setPrefColumnCount(18);to.setPrefColumnCount(12);
        var table=DataTables.<JsonNode>table("logTable","Brak zdarzeń w podanym zakresie.",400);
        var received=DataTables.column(table,"Otrzymano",174,n->logInstant(n,"receivedAt"));
        var clientTime=DataTables.column(table,"Czas zdarzenia",174,n->logInstant(n,"clientOccurredAt"));
        DataTables.format(received,MainController::logDate);
        DataTables.format(clientTime,MainController::logDate);
        DataTables.column(table,"Źródło",78,n->n.path("origin").asText());
        DataTables.column(table,"Poziom",73,n->n.path("level").asText());
        DataTables.column(table,"Zdarzenie",174,n->n.path("eventType").asText());
        DataTables.column(table,"Wiadomość",290,n->n.path("message").asText());
        var page=new AdminTable<>(gateway,"ADMIN_GET_LOGS",table,Function.identity(),
            Map.of(received,"RECEIVED_AT",clientTime,"CLIENT_OCCURRED_AT"),received,true);
        Button filter=button("Filtruj",()->{
            var args=new HashMap<String,Object>();
            if(origin.getSelectionModel().getSelectedIndex()>0)args.put("origin",origin.getValue());
            if(level.getSelectionModel().getSelectedIndex()>0)args.put("level",level.getValue());
            for(var entry:Map.of("userId",user,"auctionId",auction,"from",from,"to",to).entrySet()) {
                if(!entry.getValue().getText().isBlank())args.put(entry.getKey(),entry.getValue().getText().strip());
            }
            page.search(args);
        });
        filter.getStyleClass().add("secondary");
        for(TextField input:List.of(user,auction,from,to)) input.setOnAction(event->filter.fire());
        FlowPane filters=new FlowPane(10,10,labelled("Źródło",origin),labelled("Poziom",level),
            labelled("ID użytkownika",user),labelled("ID aukcji",auction),labelled("Od (UTC)",from),labelled("Do (UTC)",to),filter);
        filters.setRowValignment(VPos.BOTTOM);
        adminBody(label("Czasy w tabeli są w strefie Europe/Warsaw. W filtrach podaj daty w UTC.","subtitle"),filters,page);
        page.search(Map.of());
    }
    private <T> void run(Button button,Callable<T> work,Consumer<T> success) { run(button,work,success,()->{}); }
    private <T> void run(Button button,Callable<T> work,Consumer<T> success,Runnable failure) {
        int startedGeneration=generation;
        if(button!=null)button.setDisable(true);
        gateway.submit(work,(value,error)->Platform.runLater(()->{if(button!=null)button.setDisable(false);if(startedGeneration!=generation){failure.run();return;}if(error!=null){failure.run();message(error.getMessage()==null?"Nie można wykonać operacji.":error.getMessage(),true);}else success.accept(value);}));
    }
    private void message(String text,boolean error) { message.setText(text);message.getStyleClass().removeAll("error","success");if(error)message.getStyleClass().add("error"); }
    private static Label label(String text,String style) { Label label=new Label(text);label.getStyleClass().add(style);label.setWrapText(true);return label; }
    private static TextField field(String prompt) { TextField field=new TextField();field.setPromptText(prompt);return field; }
    private static TextField input(String value) { return new TextField(value); }
    private static VBox labelled(String text,Node node) { Label label=label(text,"form-label");label.setLabelFor(node);return new VBox(6,label,node); }
    private static VBox labelledPassword(String text,PasswordInput password) {
        Label label=label(text,"form-label");
        label.setLabelFor(password.editingField());
        label.setOnMouseClicked(event->password.editingField().requestFocus());
        return new VBox(6,label,password);
    }
    private static Button button(String text,Runnable action) { Button button=new Button(text);if(action!=null)button.setOnAction(e->action.run());return button; }
    private void prepareDialog(Dialog<?> dialog,String title) {
        dialog.initOwner(stage);dialog.setTitle(title);
        dialog.getDialogPane().getStylesheets().add(getClass().getResource("/ui/app.css").toExternalForm());
        if(root!=null&&root.getStyleClass().contains("light-theme")) dialog.getDialogPane().getStyleClass().addAll("app-root","light-theme");
    }
    private Dialog<ButtonType> dialog(String title) {
        Dialog<ButtonType> dialog=new Dialog<>();prepareDialog(dialog,title);dialog.setHeaderText(title);return dialog;
    }
    private boolean confirm(String title,String body) {
        Alert alert=new Alert(Alert.AlertType.CONFIRMATION,body,ButtonType.CANCEL,ButtonType.OK);
        prepareDialog(alert,"Potwierdzenie");alert.setHeaderText(title);
        localizeButtons(alert.getDialogPane(),"Potwierdź","Anuluj");
        return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;
    }
    private static void localizeButtons(DialogPane pane,String okText,String cancelText) {
        Node ok=pane.lookupButton(ButtonType.OK);if(ok instanceof Button b)b.setText(okText);
        Node cancel=pane.lookupButton(ButtonType.CANCEL);if(cancel instanceof Button b){b.setText(cancelText);b.getStyleClass().add("secondary");}
    }
    static String offersCount(long count) {
        long mod100=Math.abs(count)%100,mod10=Math.abs(count)%10;
        if(count==1)return "1 oferta";
        if(mod10>=2&&mod10<=4&&(mod100<12||mod100>14))return count+" oferty";
        return count+" ofert";
    }
    private long secondsLeft(Instant end) { return Math.max(0,java.time.Duration.between(gateway.estimatedNow(),end).getSeconds()); }
    private String remaining(Instant end) {
        if(end==null)return "—";long seconds=secondsLeft(end);
        return seconds==0?"Oczekiwanie na rozstrzygnięcie serwera":clockText(seconds);
    }
    private String cardCountdown(Instant end) {
        long seconds=secondsLeft(end);
        return seconds==0?"Rozstrzyganie…":clockText(seconds);
    }
    private static String clockText(long seconds) { return String.format("%02d:%02d:%02d",seconds/3600,(seconds/60)%60,seconds%60); }
    private static String date(Instant time) { return time==null?"—":DATE.format(time); }
    private static Instant logInstant(JsonNode row,String field) {
        JsonNode value=row.path(field);
        return value.isTextual()?Instant.parse(value.asText()):null;
    }
    private static String logDate(Instant time) { return time==null?"—":LOG_DATE.format(time); }
    static String points(long amount) { return String.format(Locale.forLanguageTag("pl-PL"),"%,d pkt",amount); }
    private static String categoryName(String code) { int i=CATEGORY_CODES.indexOf(code);return i<0?code:CATEGORY_NAMES.get(i); }
    private static long minimum(Auction a) { return a.currentPrice()==null?a.startingPrice():Math.addExact(a.currentPrice(),a.minIncrement()); }
    private static String statusName(Status status) { return switch(status){case DRAFT->"Szkic";case SCHEDULED->"Zaplanowana";case ACTIVE->"Trwa licytacja";case FINISHED->"Zakończona";case CANCELLED->"Anulowana";}; }
}
