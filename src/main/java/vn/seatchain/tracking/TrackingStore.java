package vn.seatchain.tracking;
import static vn.seatchain.tracking.Models.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
@Repository
public class TrackingStore {
 private final JdbcTemplate jdbc;private final ObjectMapper json;private final TransactionTemplate tx;
 public TrackingStore(JdbcTemplate jdbc,ObjectMapper json,org.springframework.transaction.PlatformTransactionManager manager){this.jdbc=jdbc;this.json=json;this.tx=new TransactionTemplate(manager);}
 private String encode(Object v){try{return json.writeValueAsString(v);}catch(Exception e){throw new IllegalStateException("Không thể lưu dữ liệu GPS.",e);}}
 private <T>T decode(String text,Class<T> type){try{return json.readValue(text,type);}catch(Exception e){throw new IllegalStateException("Không thể đọc dữ liệu GPS.",e);}}
 private <T>T one(String sql,Class<T> type,Object... args){var rows=jdbc.query(sql,(rs,n)->decode(rs.getString(1),type),args);return rows.isEmpty()?null:rows.get(0);}
 public <T>T locked(String key,Supplier<T> action){return tx.execute(status->{jdbc.queryForObject("SELECT guard_id FROM tracking_guards WHERE guard_id=? FOR UPDATE",Integer.class,Math.floorMod(key.hashCode(),32));return action.get();});}
 public RoutePath route(long id){return one("SELECT body FROM tracking_routes WHERE route_id=?",RoutePath.class,id);}
 public RoutePath saveRoute(long id,RoutePath path){return locked("route-"+id,()->{String body=encode(path);if(jdbc.update("UPDATE tracking_routes SET body=? WHERE route_id=?",body,id)==0)jdbc.update("INSERT INTO tracking_routes(route_id,body) VALUES (?,?)",id,body);return path;});}
 public Session session(String id){return one("SELECT body FROM tracking_snapshots WHERE session_id=?",Session.class,id);}
 public Session trip(long id){return one("SELECT body FROM tracking_snapshots WHERE trip_id=? ORDER BY updated_at DESC,session_id DESC LIMIT 1",Session.class,id);}
 public List<Session> live(long now){return jdbc.query("SELECT body FROM tracking_snapshots WHERE updated_at>? ORDER BY updated_at DESC LIMIT 200",(rs,n)->decode(rs.getString(1),Session.class),now-86400000);}
 public void save(Session s,long now){String body=encode(s);if(jdbc.update("UPDATE tracking_snapshots SET body=?,updated_at=? WHERE session_id=?",body,now,s.sessionId)==0)jdbc.update("INSERT INTO tracking_snapshots(session_id,trip_id,body,updated_at) VALUES (?,?,?,?)",s.sessionId,s.tripId,body,now);}
 public boolean point(String sessionId,Point p){Long count=jdbc.queryForObject("SELECT count(*) FROM tracking_points WHERE session_id=? AND point_id=?",Long.class,sessionId,p.id());if(count!=null&&count>0)return false;jdbc.update("INSERT INTO tracking_points(session_id,point_id,recorded_at,body) VALUES (?,?,?,?)",sessionId,p.id(),p.timestamp(),encode(p));return true;}
 public Set<String> points(String sessionId,List<Point> points){
  Map<String,Point> unique=new LinkedHashMap<>();for(Point p:points)unique.putIfAbsent(p.id(),p);
  String placeholders=String.join(",",Collections.nCopies(unique.size(),"?"));List<Object> args=new ArrayList<>();args.add(sessionId);args.addAll(unique.keySet());
  Set<String> existing=new HashSet<>(jdbc.queryForList("SELECT point_id FROM tracking_points WHERE session_id=? AND point_id IN ("+placeholders+")",String.class,args.toArray()));
  List<Object[]> rows=new ArrayList<>();Set<String> fresh=new HashSet<>();for(Point p:unique.values())if(!existing.contains(p.id())){rows.add(new Object[]{sessionId,p.id(),p.timestamp(),encode(p)});fresh.add(p.id());}
  if(!rows.isEmpty())jdbc.batchUpdate("INSERT INTO tracking_points(session_id,point_id,recorded_at,body) VALUES (?,?,?,?)",rows);
  return fresh;
 }
 public void prune(int days){long cutoff=System.currentTimeMillis()-days*86400000L;tx.executeWithoutResult(s->{jdbc.update("DELETE FROM tracking_points WHERE recorded_at<?",cutoff);jdbc.update("DELETE FROM tracking_snapshots WHERE updated_at<?",cutoff);});}
}
