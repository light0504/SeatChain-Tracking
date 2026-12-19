package vn.seatchain.tracking;
import static vn.seatchain.tracking.Models.*;
import java.util.*;import java.security.*;import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;import org.springframework.http.HttpStatus;import org.springframework.web.server.ResponseStatusException;
@Service
public class TrackingService {
 private final TrackingStore store;private final CapstoneClient capstone;
 private record Quota(long start,int count){}
 private final Map<String,Quota> quotas=new HashMap<>();
 public TrackingService(TrackingStore store,CapstoneClient capstone){this.store=store;this.capstone=capstone;}
 private synchronized void limit(String token,long now){String key;try{key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
  quotas.entrySet().removeIf(e->now-e.getValue().start()>60000);Quota q=quotas.getOrDefault(key,new Quota(now,0));if(q.count()>=30||quotas.size()>=10000&&!quotas.containsKey(key))throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Gửi vị trí quá nhanh. Vui lòng thử lại.");quotas.put(key,new Quota(q.start(),q.count()+1));
 }
 private static boolean finite(Double v){return v!=null&&Double.isFinite(v);}
 public Accepted ingest(String token,Batch batch){
  if(token==null||token.isBlank()||token.length()>100)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Phiên GPS không hợp lệ.");
  long now=System.currentTimeMillis();limit(token,now);Snapshot snapshot=capstone.inspect(token);
  if(batch==null||batch.points()==null||batch.points().isEmpty()||batch.points().size()>100)throw bad("Mỗi lần gửi từ 1 đến 100 vị trí.");
  for(Point p:batch.points())if(p==null||p.id()==null||!p.id().matches("[a-zA-Z0-9-]{8,64}")||!finite(p.latitude())||Math.abs(p.latitude())>90||!finite(p.longitude())||Math.abs(p.longitude())>180||p.timestamp()==null||p.timestamp()>now+30000||p.timestamp()<now-86400000||!finite(p.accuracy())||p.accuracy()<0||p.accuracy()>10000)throw bad("Vị trí hoặc thời gian không hợp lệ.");
  return store.locked(snapshot.sessionId(),()->{
   Session saved=store.session(snapshot.sessionId());Session s=saved==null?new Session():saved;s.update(snapshot);
   if(s.route==null){RoutePath route=store.route(s.routeId);if(route!=null&&route.stops().stream().map(RouteStop::stopId).toList().equals(s.stops.stream().map(Stop::stopId).toList()))s.route=route;}
   var ordered=batch.points().stream().sorted(Comparator.comparingLong(Point::timestamp)).toList();Set<String> fresh=store.points(s.sessionId,ordered);List<String> ack=new ArrayList<>();for(Point p:ordered){ack.add(p.id());if(fresh.remove(p.id())&&p.accuracy()<=100)Geometry.apply(s,p);}
   store.save(s,now);return new Accepted(ack,Geometry.view(s,now,false),s.expiresAt);
  });
 }
 public RoutePath route(long id){return store.route(id);}
 public RoutePath saveRoute(long id,RoutePath route){return store.saveRoute(id,Geometry.validate(route));}
 public View trip(long id,boolean path){Session s=store.trip(id);return s==null?null:Geometry.view(s,System.currentTimeMillis(),path);}
 public List<View> live(){long now=System.currentTimeMillis();return store.live(now).stream().map(s->Geometry.view(s,now,false)).toList();}
 private ResponseStatusException bad(String m){return new ResponseStatusException(HttpStatus.BAD_REQUEST,m);}
}
