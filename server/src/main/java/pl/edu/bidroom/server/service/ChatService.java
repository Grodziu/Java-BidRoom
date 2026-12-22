package pl.edu.bidroom.server.service;

import com.fasterxml.jackson.databind.JsonNode;
import pl.edu.bidroom.common.BusinessException;
import pl.edu.bidroom.common.Json;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.ChatMessage;
import pl.edu.bidroom.common.Models.ChatPeer;
import pl.edu.bidroom.common.Models.User;
import pl.edu.bidroom.server.persistence.AuctionRepository;
import pl.edu.bidroom.server.persistence.Database;
import pl.edu.bidroom.server.persistence.Sql;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static pl.edu.bidroom.common.BusinessException.require;

public final class ChatService {
    private static final int MAX_BODY_LENGTH = 500;
    private static final int MAX_PER_WINDOW = 20;
    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(15);

    private final Database db;
    private final AuthService auth;
    private final AuctionRepository auctions;
    private final Clock clock;
    private final ConcurrentHashMap<Long, Deque<Long>> rateWindows = new ConcurrentHashMap<>();
    private Consumer<ChatMessage> onMessage = msg -> { };

    public ChatService(Database db, AuthService auth, AuctionRepository auctions, Clock clock) {
        this.db = db;
        this.auth = auth;
        this.auctions = auctions;
        this.clock = clock;
    }

    public void onMessage(Consumer<ChatMessage> listener) {
        this.onMessage = listener == null ? msg -> { } : listener;
    }

    public List<ChatPeer> peers(User actor, Set<Long> onlineUserIds) throws Exception {
        require(actor != null, "AUTH_REQUIRED", "Zaloguj się, aby zobaczyć listę użytkowników.");
        Set<Long> online = onlineUserIds == null ? Set.of() : onlineUserIds;
        List<ChatPeer> list = db.read(c -> Sql.list(c,
            "SELECT u.id, u.login_normalized, u.display_name, u.role, "
                + "(SELECT MAX(m.created_at) FROM chat_message m "
                + " WHERE m.auction_id IS NULL AND m.recipient_id IS NOT NULL "
                + "   AND ((m.sender_id = ? AND m.recipient_id = u.id) OR (m.sender_id = u.id AND m.recipient_id = ?))) AS last_at "
                + "FROM app_user u "
                + "WHERE u.enabled = true AND NOT u.demo_seller AND u.id <> ? "
                + "ORDER BY u.display_name ASC, u.id ASC LIMIT 200",
            rs -> {
                long id = rs.getLong("id");
                Timestamp lastTs = rs.getTimestamp("last_at");
                return new ChatPeer(
                    id,
                    rs.getString("login_normalized"),
                    rs.getString("display_name"),
                    "ADMIN".equals(rs.getString("role")),
                    online.contains(id),
                    lastTs == null ? null : lastTs.toInstant()
                );
            },
            actor.id(), actor.id(), actor.id()
        ));
        List<ChatPeer> sorted = new ArrayList<>(list);
        sorted.sort(Comparator
            .comparing(ChatPeer::lastMessageAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(ChatPeer::online, Comparator.reverseOrder())
            .thenComparing(p -> p.displayName() == null ? "" : p.displayName(), String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(ChatPeer::id));
        return sorted;
    }

    public ChatMessage send(User actor, UUID auctionId, Long recipientId, String rawBody) throws Exception {
        require(actor != null, "AUTH_REQUIRED", "Zaloguj się, aby pisać na czacie.");
        require(auctionId == null || recipientId == null, "BAD_REQUEST",
            "Wiadomość może dotyczyć czatu ogólnego, aukcji albo konkretnego użytkownika.");
        if (recipientId != null) {
            require(!recipientId.equals(actor.id()), "VALIDATION_ERROR",
                "Nie możesz wysłać prywatnej wiadomości do samego siebie.");
        }
        String body = sanitize(rawBody);
        require(!body.isEmpty() && body.length() <= MAX_BODY_LENGTH, "VALIDATION_ERROR",
            "Wiadomość musi mieć od 1 do " + MAX_BODY_LENGTH + " znaków.");
        enforceRateLimit(actor.id());

        Instant now = clock.instant();
        ChatMessage saved = db.transaction(c -> {
            User active = auth.active(c, actor.id(), false);
            String recipientName = null;
            if (auctionId != null) {
                Auction auction = auctions.get(c, auctionId, false);
                AuctionRepository.visible(auction, active);
            } else if (recipientId != null) {
                User target = auth.active(c, recipientId, false);
                require(!Boolean.TRUE.equals(Sql.one(c, "SELECT demo_seller FROM app_user WHERE id=?", r -> r.getBoolean(1), target.id())),
                    "FORBIDDEN", "Nie można wysyłać wiadomości prywatnych do konta systemowego.");
                recipientName = target.displayName();
            }
            try (var ps = c.prepareStatement(
                "INSERT INTO chat_message(auction_id, recipient_id, sender_id, body, created_at) "
                    + "VALUES (?, ?, ?, ?, ?) RETURNING id, created_at")) {
                if (auctionId == null) ps.setNull(1, Types.OTHER);
                else ps.setObject(1, auctionId);
                if (recipientId == null) ps.setNull(2, Types.BIGINT);
                else ps.setLong(2, recipientId);
                ps.setLong(3, active.id());
                ps.setString(4, body);
                ps.setObject(5, now.atOffset(java.time.ZoneOffset.UTC));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    long id = rs.getLong("id");
                    Instant createdAt = rs.getTimestamp("created_at").toInstant();
                    return new ChatMessage(
                        id, auctionId, recipientId, recipientName,
                        active.id(), active.displayName(), active.admin(), body, createdAt
                    );
                }
            }
        });
        onMessage.accept(saved);
        return saved;
    }

    public List<ChatMessage> history(User actor, UUID auctionId, Long peerId, int limit) throws Exception {
        require(actor != null, "AUTH_REQUIRED", "Zaloguj się, aby odczytać czat.");
        require(auctionId == null || peerId == null, "BAD_REQUEST",
            "Wybierz czat ogólny, aukcję albo jednego rozmówcę.");
        if (peerId != null) {
            require(!peerId.equals(actor.id()), "VALIDATION_ERROR",
                "Wybierz innego użytkownika do rozmowy prywatnej.");
        }
        int bounded = Math.clamp(limit, 1, 100);
        return db.read(c -> {
            if (auctionId != null) {
                Auction auction = auctions.get(c, auctionId, false);
                AuctionRepository.visible(auction, actor);
            } else if (peerId != null) {
                User peer = auth.active(c, peerId, false);
                require(!Boolean.TRUE.equals(Sql.one(c, "SELECT demo_seller FROM app_user WHERE id=?", r -> r.getBoolean(1), peer.id())),
                    "FORBIDDEN", "Konto systemowe nie obsługuje rozmów prywatnych.");
            }
            List<ChatMessage> newestFirst;
            String baseSelect =
                "SELECT m.id, m.auction_id, m.recipient_id, r.display_name AS recipient_name, "
                    + "m.sender_id, u.display_name AS sender_name, u.role, m.body, m.created_at "
                    + "FROM chat_message m "
                    + "JOIN app_user u ON u.id = m.sender_id "
                    + "LEFT JOIN app_user r ON r.id = m.recipient_id ";
            if (auctionId != null) {
                newestFirst = Sql.list(c,
                    baseSelect + "WHERE m.auction_id = ? AND m.recipient_id IS NULL ORDER BY m.id DESC LIMIT ?",
                    ChatService::map, auctionId, bounded);
            } else if (peerId != null) {
                newestFirst = Sql.list(c,
                    baseSelect + "WHERE m.auction_id IS NULL AND m.recipient_id IS NOT NULL "
                        + "AND ((m.sender_id = ? AND m.recipient_id = ?) OR (m.sender_id = ? AND m.recipient_id = ?)) "
                        + "ORDER BY m.id DESC LIMIT ?",
                    ChatService::map, actor.id(), peerId, peerId, actor.id(), bounded);
            } else {
                newestFirst = Sql.list(c,
                    baseSelect + "WHERE m.auction_id IS NULL AND m.recipient_id IS NULL ORDER BY m.id DESC LIMIT ?",
                    ChatService::map, bounded);
            }
            List<ChatMessage> chronological = new ArrayList<>(newestFirst);
            Collections.reverse(chronological);
            return chronological;
        });
    }

    public List<JsonNode> adminLogs(String scope, String userQuery, String auctionQuery, String textQuery,
                                    int offset, int limit) throws Exception {
        String safeScope = scope == null ? "" : scope.strip().toUpperCase(java.util.Locale.ROOT);
        require(safeScope.isEmpty() || Set.of("GLOBAL", "DIRECT", "AUCTION").contains(safeScope),
            "BAD_REQUEST", "Nieprawidłowy zakres logów czatu.");
        String userFilter = userQuery == null ? "" : userQuery.strip();
        String userLike = "%" + escapeLike(userFilter.toLowerCase(java.util.Locale.ROOT)) + "%";
        String auctionFilter = auctionQuery == null ? "" : auctionQuery.strip();
        String auctionClean = auctionFilter.startsWith("#") ? auctionFilter.substring(1) : auctionFilter;
        String textFilter = textQuery == null ? "" : textQuery.strip();
        String textLike = "%" + escapeLike(textFilter.toLowerCase(java.util.Locale.ROOT)) + "%";

        String sql =
            "SELECT m.id, m.auction_id, m.recipient_id, m.sender_id, m.body, m.created_at, "
                + "s.login_normalized AS sender_login, s.display_name AS sender_name, s.role AS sender_role, s.enabled AS sender_enabled, "
                + "r.login_normalized AS recipient_login, r.display_name AS recipient_name, "
                + "a.auction_number, a.title AS auction_title "
                + "FROM chat_message m "
                + "JOIN app_user s ON s.id = m.sender_id "
                + "LEFT JOIN app_user r ON r.id = m.recipient_id "
                + "LEFT JOIN auction a ON a.id = m.auction_id "
                + "WHERE (? = '' "
                + "       OR (? = 'GLOBAL' AND m.auction_id IS NULL AND m.recipient_id IS NULL) "
                + "       OR (? = 'DIRECT' AND m.recipient_id IS NOT NULL) "
                + "       OR (? = 'AUCTION' AND m.auction_id IS NOT NULL)) "
                + "  AND (? = '' OR m.sender_id::text = ? OR m.recipient_id::text = ? "
                + "       OR lower(s.login_normalized) LIKE ? ESCAPE '\\' "
                + "       OR lower(s.display_name) LIKE ? ESCAPE '\\' "
                + "       OR lower(coalesce(r.login_normalized, '')) LIKE ? ESCAPE '\\' "
                + "       OR lower(coalesce(r.display_name, '')) LIKE ? ESCAPE '\\') "
                + "  AND (? = '' OR m.auction_id::text = ? OR a.auction_number::text = ?) "
                + "  AND (? = '' OR lower(m.body) LIKE ? ESCAPE '\\' "
                + "       OR lower(s.login_normalized) LIKE ? ESCAPE '\\' "
                + "       OR lower(s.display_name) LIKE ? ESCAPE '\\' "
                + "       OR lower(coalesce(r.login_normalized, '')) LIKE ? ESCAPE '\\' "
                + "       OR lower(coalesce(r.display_name, '')) LIKE ? ESCAPE '\\' "
                + "       OR lower(coalesce(a.title, '')) LIKE ? ESCAPE '\\') "
                + "ORDER BY m.id DESC LIMIT ? OFFSET ?";

        return db.read(c -> Sql.<JsonNode>list(c, sql, rs -> {
            var o = Json.object();
            o.put("id", rs.getLong("id"));
            UUID aid = rs.getObject("auction_id", UUID.class);
            long rawRec = rs.getLong("recipient_id");
            Long recId = rs.wasNull() ? null : rawRec;
            String kind = aid != null ? "AUCTION" : recId != null ? "DIRECT" : "GLOBAL";
            o.put("scope", kind);
            o.put("body", rs.getString("body"));
            o.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
            o.put("senderId", rs.getLong("sender_id"));
            o.put("senderLogin", rs.getString("sender_login"));
            o.put("senderName", rs.getString("sender_name"));
            o.put("senderRole", rs.getString("sender_role"));
            o.put("senderEnabled", rs.getBoolean("sender_enabled"));
            if (recId == null) o.putNull("recipientId");
            else o.put("recipientId", recId);
            o.put("recipientLogin", rs.getString("recipient_login"));
            o.put("recipientName", rs.getString("recipient_name"));
            if (aid == null) o.putNull("auctionId");
            else o.put("auctionId", aid.toString());
            long num = rs.getLong("auction_number");
            if (rs.wasNull()) o.putNull("auctionNumber");
            else o.put("auctionNumber", num);
            o.put("auctionTitle", rs.getString("auction_title"));
            return o;
        }, safeScope, safeScope, safeScope, safeScope,
            userFilter, userFilter, userFilter, userLike, userLike, userLike, userLike,
            auctionFilter, auctionFilter, auctionClean,
            textFilter, textLike, textLike, textLike, textLike, textLike, textLike,
            limit, offset));
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private void enforceRateLimit(Long userId) {
        long now = System.nanoTime();
        if (rateWindows.size() > 1024) {
            rateWindows.entrySet().removeIf(entry -> {
                Deque<Long> q = entry.getValue();
                synchronized (q) {
                    while (!q.isEmpty() && now - q.peekFirst() > WINDOW_NANOS) q.removeFirst();
                    return q.isEmpty();
                }
            });
        }
        Deque<Long> timestamps = rateWindows.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && now - timestamps.peekFirst() > WINDOW_NANOS) {
                timestamps.removeFirst();
            }
            if (timestamps.size() >= MAX_PER_WINDOW) {
                throw new BusinessException("RATE_LIMITED", "Wysyłasz wiadomości zbyt szybko. Poczekaj chwilę.");
            }
            timestamps.addLast(now);
        }
    }

    private static String sanitize(String raw) {
        if (raw == null) return "";
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder sb = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c == '\u0000' || c == '\u007F' || AuthService.isBidiControl(c)) continue;
            if (c < 0x20 && c != '\n') continue;
            sb.append(c);
        }
        return sb.toString().strip();
    }

    private static ChatMessage map(ResultSet rs) throws SQLException {
        long rawRecipient = rs.getLong("recipient_id");
        Long recipientId = rs.wasNull() ? null : rawRecipient;
        return new ChatMessage(
            rs.getLong("id"),
            rs.getObject("auction_id", UUID.class),
            recipientId,
            rs.getString("recipient_name"),
            rs.getLong("sender_id"),
            rs.getString("sender_name"),
            "ADMIN".equals(rs.getString("role")),
            rs.getString("body"),
            rs.getTimestamp("created_at").toInstant()
        );
    }
}
