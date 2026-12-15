package pl.edu.bidroom.server.service;

import pl.edu.bidroom.common.Models.Draft;
import pl.edu.bidroom.common.Models.User;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

public final class DemoAuctions {
    private static final String PK_DESCRIPTION = " Aukcja demonstracyjna BidRoom w wirtualnych punktach. Zdjęcie ze sklepu PK.";
    private static final String COMMUNITY_DESCRIPTION = " Przykładowa aukcja społecznościowa BidRoom w wirtualnych punktach — w aplikacji można wystawiać dowolne przedmioty.";
    private record Product(String key,String title,String description,String suffix,String category,String resourcePath,
                           long price,long increment,long delaySeconds,long durationSeconds) { }

    private static final List<Product> PRODUCTS = List.of(
        new Product("hoodie","Bluza z kapturem PK","Granatowa bluza z logo Politechniki Krakowskiej.",PK_DESCRIPTION,
            "ACCESSORIES","/demo/pk-shop/hoodie.jpg",120,10,0,2700),
        new Product("notebook","Notes A5 • 80 lat PK","Jubileuszowy notes z niebieską okładką inspirowaną muralem PK.",PK_DESCRIPTION,
            "BOOKS","/demo/pk-shop/notebook.jpg",25,5,0,240),
        new Product("keyboard","Klawiatura mechaniczna 75%","Kompaktowa klawiatura mechaniczna w aluminiowej obudowie z podświetleniem i cichymi przełącznikami.",COMMUNITY_DESCRIPTION,
            "ELECTRONICS","/demo/community/keyboard.jpg",260,15,0,1800),
        new Product("bag","Torba bawełniana „Polibuda”","Jasna torba z kolorowym wizerunkiem Tadeusza Kościuszki.",PK_DESCRIPTION,
            "ACCESSORIES","/demo/pk-shop/bag.jpg",40,5,180,600),
        new Product("headphones","Słuchawki bezprzewodowe ANC","Wokółuszne słuchawki z aktywną redukcją szumów i aluminiowym pałąkiem.",COMMUNITY_DESCRIPTION,
            "ELECTRONICS","/demo/community/headphones.jpg",320,20,300,1500),
        new Product("thermos","Kubek termiczny PK","Granatowy kubek termiczny z oznaczeniem uczelni.",PK_DESCRIPTION,
            "OTHER","/demo/pk-shop/thermos.png",60,5,600,2100)
    );

    private DemoAuctions() { }

    public static int populate(AuthService auth,AuctionService auctions,Clock clock) throws Exception {
        User seller = auth.demoSeller();
        Instant now = clock.instant();
        int published = 0;
        for (Product product : PRODUCTS) {
            Instant start = product.delaySeconds()==0 ? null : now.plusSeconds(product.delaySeconds());
            Draft draft = new Draft(null,0,product.title(),product.description()+product.suffix(),product.category(),
                product.price(),product.increment(),start,product.durationSeconds());
            if (auctions.publishDemo(seller,product.key(),draft,photo(product.resourcePath()))) published++;
        }
        return published;
    }

    private static byte[] photo(String resourcePath) throws IOException {
        try (var stream = DemoAuctions.class.getResourceAsStream(resourcePath)) {
            if (stream==null) throw new IOException("Brak zdjęcia produktu demonstracyjnego: "+resourcePath);
            return stream.readNBytes(PhotoService.MAX_BYTES+1);
        }
    }
}
