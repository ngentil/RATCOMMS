package app.ratcomms;
import org.json.*; import java.util.*;
/** Writes "label TAB tx-or-rx TAB config-json" for every job type on every board, plus chosen scenarios. */
public class Gen {
  static List<Job.In> ins(String type,int max,List<Integer> pins){List<Job.In> r=new ArrayList<>();int n=0;for(String id:Job.inputs(type)){if(n>=max)break;Job.In i=Job.In.make(id,null);i.ch=n+1;i.pin=pins.get(n++);r.add(i);}while(type.endsWith("own")&&n<max){Job.In i=Job.In.make("c"+n,"Input "+n);i.ch=n+1;i.pin=pins.get(n);i.type=Job.TYPES[n%4];n++;r.add(i);}return r;}
  static JSONObject base(Boards.Board b,String role)throws Exception{return new JSONObject().put("name",role).put("role",role).put("group","a1b2c3d4").put("key","00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff").put("channel",1).put("encrypt",true).put("led",new JSONObject().put("pin",b.ledPin).put("type",b.ledType).put("active_low",b.ledLow)).put("link","espnow");}
  static void tx(String l,Boards.Board b,List<Job.In> in,String type)throws Exception{JSONObject c=base(b,"TX").put("inputs",Job.inputsJson(in,type)).put("outputs",new JSONArray()).put("map",new JSONArray());int[] w=Job.cable(b);if(w!=null)c.put("wired",new JSONObject().put("tx",w[0]).put("rx",w[1]).put("baud",115200));System.out.println(l+"\tTX\t"+c);}
  static void rx(String l,Boards.Board b,List<Job.Out> o,List<Job.In> in,String type,String link)throws Exception{JSONObject c=base(b,"RX").put("inputs",new JSONArray()).put("outputs",Job.outputsJson(o,in,type,link)).put("map",Job.mapJson("00000001",o,in));JSONObject a=Job.armJson("00000001",o,in);if(a!=null)c.put("arm",a);System.out.println(l+"\tRX\t"+c);}
  static List<Job.Out> outs(String type,int max,List<Integer> pins,List<Job.In> in){List<Job.Out> r=new ArrayList<>();int n=0;List<String> ids=new ArrayList<>(Arrays.asList(Job.outputs(type)));if(type.endsWith("own"))for(Job.In i:in)ids.add("x"+i.ch);for(String id:ids){if(n>=max)break;Job.Out o=Job.Out.make(id,"Output "+n);o.ch=n+1;o.pin=pins.get(n++);o.low=false;o.by.addAll(Job.usual(o,in,type));if(id.startsWith("x"))o.by.add(Integer.parseInt(id.substring(1)));r.add(o);}return r;}
  public static void main(String[] a)throws Exception{
    String[] types={"bike","car","truck","trailer","vown","gate","alarm","pump","own"};
    for(Boards.Board b:Boards.ALL){List<Integer> pi=Job.pins(b,false),po=Job.pins(b,true);
      if(new HashSet<>(pi).size()!=pi.size()||new HashSet<>(po).size()!=po.size())throw new Exception("dup pins "+b.id);
      for(String t:types){List<Job.In> in=ins(t,Math.min(16,pi.size()),pi);if(in.isEmpty())continue;tx(b.id+" "+t,b,in,t);List<Job.Out> o=outs(t,Math.min(16,po.size()),po,in);if(!o.isEmpty())rx(b.id+" "+t,b,o,in,t,"air");String p=Job.problem(o,in,"air");if(p!=null)throw new Exception(b.id+" "+t+": "+p);}}
    Boards.Board s=Boards.ALL[0];List<Integer> pi=Job.pins(s,false),po=Job.pins(s,true);
    List<Job.In> car=ins("car",16,pi);tx("S car",s,car,"car");rx("S car",s,outs("car",16,po,car),car,"car","air");
    List<Job.In> al=ins("alarm",16,pi);for(Job.In i:al)if(i.arm()){i.exit=2;i.entry=2;}Job.In g=Job.In.make("c1","Garage");g.ch=7;g.pin=pi.get(6);al.add(g);
    List<Job.Out> ao=outs("alarm",16,po,al);for(Job.Out o:ao){if(o.tail>0)o.tail=3;if(o.id.equals("strobe"))o.nc=true;}tx("S alarm",s,al,"alarm");rx("S alarm",s,ao,al,"alarm","air");
    System.err.println("pins S3: "+pi+" cable "+Arrays.toString(Job.cable(s)));
    if(Job.problem(outs("car",16,po,car),car,"lora")==null)throw new Exception("starter over LoRa allowed");
    for(Job.Out o:outs("car",16,po,car))if(o.crank()&&Job.choices(o,car).size()!=1)throw new Exception("starter choices");
  }
}
