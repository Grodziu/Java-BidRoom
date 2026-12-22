package pl.edu.bidroom.server.persistence;

import pl.edu.bidroom.common.*;
import pl.edu.bidroom.common.Models.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;

public final class AuctionRepository {
    private static final String SELECT="SELECT a.*,o.display_name owner_name,l.display_name leader_name FROM auction a JOIN app_user o ON o.id=a.owner_id LEFT JOIN app_user l ON l.id=a.leader_id ";
    public Auction get(Connection c,UUID id,boolean lock) throws SQLException {
        Auction a=Sql.one(c,SELECT+"WHERE a.id=?"+(lock?" FOR UPDATE OF a":""),this::map,id);
        if(a==null) throw new BusinessException("NOT_FOUND","Nie znaleziono aukcji."); return a;
    }
    public List<Auction> live(Connection c) throws SQLException { return Sql.list(c,SELECT+"WHERE a.status IN ('ACTIVE','SCHEDULED') ORDER BY a.id",this::map); }
    public boolean hasLiveDemo(Connection c,String key) throws SQLException {
        return Sql.one(c,"SELECT 1 FROM auction WHERE demo_product_key=? AND status IN ('SCHEDULED','ACTIVE')",r->r.getInt(1),key)!=null;
    }

    public WinNotice unreadWin(Connection c,Long winner) throws SQLException {
        return Sql.one(c,"""
            SELECT a.id,a.auction_number,a.title,a.current_price
            FROM auction a
            WHERE a.status='FINISHED' AND a.leader_id=?
              AND NOT EXISTS (SELECT 1 FROM auction_win_ack seen WHERE seen.auction_id=a.id)
            ORDER BY a.finished_at,a.id
            LIMIT 1
            """,r -> new WinNotice(r.getObject(1,UUID.class),r.getLong(2),r.getString(3),r.getLong(4)),winner);
    }

    public void acknowledgeWin(Connection c,Long winner,UUID auction,Instant now) throws SQLException {
        Sql.update(c,"""
            INSERT INTO auction_win_ack(auction_id,acknowledged_at)
            SELECT id,? FROM auction WHERE id=? AND status='FINISHED' AND leader_id=?
            ON CONFLICT (auction_id) DO NOTHING
            """,now,auction,winner);
    }
    public enum CatalogSort {
        NEWEST("a.created_at DESC, a.id"),
        ENDING_SOON("a.end_at ASC NULLS LAST, a.created_at DESC, a.id"),
        MOST_BIDS("a.bid_count DESC, a.end_at ASC NULLS LAST, a.id"),
        HIGHEST_PRICE("COALESCE(a.current_price, a.starting_price) DESC, a.id");
        private final String sql;
        CatalogSort(String sql) { this.sql=sql; }
    }
    public List<Auction> catalog(Connection c,User user,String view,String query,String category,CatalogSort sort,int offset,int limit) throws SQLException {
        String condition=switch(view) {
            case "active" -> "a.status='ACTIVE'";
            case "mine" -> "a.owner_id=?";
            case "mine_active" -> "a.owner_id=? AND a.status IN ('ACTIVE','SCHEDULED')";
            case "mine_drafts" -> "a.owner_id=? AND a.status='DRAFT'";
            case "mine_finished" -> "a.owner_id=? AND a.status IN ('FINISHED','CANCELLED')";
            case "bidding" -> "EXISTS (SELECT 1 FROM bid b WHERE b.auction_id=a.id AND b.bidder_id=?)";
            case "bidding_active" -> "a.status='ACTIVE' AND EXISTS (SELECT 1 FROM bid b WHERE b.auction_id=a.id AND b.bidder_id=?)";
            case "won" -> "a.status='FINISHED' AND a.leader_id=?";
            case "won_unacked" -> "a.status='FINISHED' AND a.leader_id=? AND NOT EXISTS (SELECT 1 FROM auction_win_ack w WHERE w.auction_id=a.id)";
            case "won_acked" -> "a.status='FINISHED' AND a.leader_id=? AND EXISTS (SELECT 1 FROM auction_win_ack w WHERE w.auction_id=a.id)";
            case "history" -> "a.status IN ('FINISHED','CANCELLED') AND (a.published_at IS NOT NULL OR a.owner_id=? OR ?)";
            case "scheduled" -> "a.status='SCHEDULED'";
            case "admin_all" -> "1=1";
            default -> throw new BusinessException("BAD_REQUEST","Nieznany widok katalogu.");
        };
        List<Object> p=new ArrayList<>();
        if(Set.of("mine","mine_active","mine_drafts","mine_finished","bidding","bidding_active","won","won_unacked","won_acked","history").contains(view)) p.add(user.id());
        if(view.equals("history")) p.add(user.admin());
        p.add("%"+pl.edu.bidroom.server.service.AuthService.escapeLike(query.toLowerCase(Locale.ROOT))+"%"); p.add(category); p.add(category); p.add(limit); p.add(offset);
        String orderPrefix=view.equals("bidding")?"CASE a.status WHEN 'ACTIVE' THEN 0 WHEN 'SCHEDULED' THEN 1 ELSE 2 END, ":"";
        return Sql.list(c,SELECT+"WHERE "+condition+" AND lower(a.title) LIKE ? ESCAPE '\\' AND (?='' OR a.category=?) ORDER BY "+orderPrefix+sort.sql+" LIMIT ? OFFSET ?",this::map,p.toArray());
    }
    public Map<String,Object> outcomeSummary(Connection c,UUID auctionId) throws SQLException {
        return Sql.one(c,"""
            SELECT
              (SELECT count(DISTINCT bidder_id) FROM bid WHERE auction_id=?),
              (SELECT count(*) FROM auction_event WHERE auction_id=? AND event_type='EXTENDED'),
              (SELECT acknowledged_at FROM auction_win_ack WHERE auction_id=?) AS ack_at
            """,r->{
                var map=new LinkedHashMap<String,Object>();
                map.put("uniqueBidders",r.getLong(1));
                map.put("extensionCount",r.getLong(2));
                Instant ack=Sql.time(r,"ack_at");
                map.put("winnerAcknowledgedAt",ack==null?null:ack.toString());
                return map;
            },auctionId,auctionId,auctionId);
    }
    public Map<String,Long> userStats(Connection c,Long userId) throws SQLException {
        return Sql.one(c,"""
            SELECT
              (SELECT count(*) FROM auction WHERE status='ACTIVE' AND leader_id=?),
              (SELECT count(*) FROM auction a WHERE a.status='ACTIVE' AND (a.leader_id IS NULL OR a.leader_id<>?) AND EXISTS (SELECT 1 FROM bid b WHERE b.auction_id=a.id AND b.bidder_id=?)),
              (SELECT count(*) FROM auction WHERE status='FINISHED' AND leader_id=?),
              (SELECT count(*) FROM bid WHERE bidder_id=?),
              (SELECT count(*) FROM auction WHERE owner_id=?)
            """,r->Map.of(
                "activeLeading",r.getLong(1),
                "activeOutbid",r.getLong(2),
                "wonAuctions",r.getLong(3),
                "totalBids",r.getLong(4),
                "createdAuctions",r.getLong(5)
            ),userId,userId,userId,userId,userId,userId);
    }
    public List<Map<String,Object>> adminAudit(Connection c,String kind,int offset,int limit) throws SQLException {
        return Sql.list(c,"""
            SELECT occurred_at, source, action, actor_name, summary FROM (
              SELECT e.occurred_at, 'AUCTION' AS source, e.event_type AS action,
                     COALESCE(u.display_name, 'Automat') AS actor_name,
                     'Aukcja #' || a.auction_number || ' (' || a.title || ') · v' || e.auction_version AS summary,
                     e.id
              FROM auction_event e
              JOIN auction a ON a.id=e.auction_id
              LEFT JOIN app_user u ON u.id=e.actor_id
              UNION ALL
              SELECT s.occurred_at, 'SECURITY' AS source, s.action,
                     COALESCE(act.display_name, 'System') AS actor_name,
                     COALESCE('Konto #' || tgt.id || ' (' || tgt.login_normalized || ')', '') AS summary,
                     s.id
              FROM security_audit s
              LEFT JOIN app_user act ON act.id=s.actor_id
              LEFT JOIN app_user tgt ON tgt.id=s.target_user_id
            ) combined
            WHERE (?='' OR source=?)
            ORDER BY occurred_at DESC, id
            LIMIT ? OFFSET ?
            """,r->Map.of(
                "occurredAt",Sql.time(r,"occurred_at").toString(),
                "source",r.getString("source"),
                "action",r.getString("action"),
                "actor",r.getString("actor_name"),
                "summary",r.getString("summary")
            ),kind,kind,limit,offset);
    }
    public List<Bid> bids(Connection c,UUID id,long after,int limit) throws SQLException {
        return Sql.list(c,"SELECT b.*,u.display_name FROM bid b JOIN app_user u ON u.id=b.bidder_id WHERE auction_id=? AND sequence_no>? ORDER BY sequence_no LIMIT ?",r -> new Bid(r.getObject("id",UUID.class),r.getLong("sequence_no"),r.getLong("bidder_id"),r.getString("display_name"),r.getLong("amount"),Sql.time(r,"accepted_at")),id,after,limit);
    }
    public void event(Connection c,Auction a,String type,Long actor,Instant now,Object details) throws SQLException {
        Sql.update(c,"INSERT INTO auction_event VALUES (?,?,?,?,?,?,?::jsonb)",UUID.randomUUID(),a.auctionId(),a.version(),type,actor,now,new String(Json.bytes(details),java.nio.charset.StandardCharsets.UTF_8));
    }
    private Auction map(ResultSet r) throws SQLException {
        return new Auction(r.getObject("id",UUID.class),r.getLong("owner_id"),r.getString("owner_name"),r.getString("title"),r.getString("description"),r.getString("category"),Status.valueOf(r.getString("status")),r.getLong("starting_price"),r.getLong("min_increment"),Sql.time(r,"start_at"),Sql.time(r,"initial_end_at"),Sql.time(r,"end_at"),r.getLong("duration_seconds"),(Long)r.getObject("current_price"),(Long)r.getObject("leader_id"),r.getString("leader_name"),r.getLong("bid_count"),r.getLong("version"),Sql.time(r,"published_at"),Sql.time(r,"finished_at"),r.getString("cancel_reason"),r.getLong("auction_number"),r.getLong("photo_version"));
    }
    public static void visible(Auction a,User user) {
        BusinessException.require(a.publishedAt()!=null||a.ownerId().equals(user.id())||user.admin(),"NOT_FOUND","Nie znaleziono aukcji.");
    }
}
