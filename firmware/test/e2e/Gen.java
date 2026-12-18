package app.ratcomms;
import org.json.*; import java.util.*;
/** Writes "label TAB tx-or-rx TAB config-json" for every job type on every board, plus chosen scenarios. */
public class Gen {
  static List<Job.In> ins(String type,int max,List<Integer> pins){List<Job.In> r=new ArrayList<>();int n=0;for(String id:Job.inputs(type)){if(n>=max)break;Job.In i=Job.In.make(id,null);i.ch=n+1;i.pin=pins.get(n++);r.add(i);}while(type.endsWith("own")&&n<max){Job.In i=Job.In.make("c"+n,"Input "+n);i.ch=n+1;i.pin=pins.get(n);i.type=Job.TYPES[n%4];n++;r.add(i);}return r;}
  static JSONObject base(Boards.Board b,String role)throws Exception{return new JSONObject().put("name",role).put("role",role).put("group","a1b2c3d4").put("key","00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff").put("channel",1).put("encrypt",true).put("led",new JSONObject().put("pin",b.ledPin).put("type",b.ledType).put("active_low",b.ledLow)).put("link","espnow");}
  static void tx(String l,Boards.Board b,List<Job.In> in,String type)throws Exception{JSONObject c=base(b,"TX").put("inputs",Job.inputsJson(in,type)).put("outputs",new JSONArray()).put("map",new JSONArray());int[] w=Job.cable(b);if(w!=null)c.put("wired",new JSONObject().put("tx",w[0]).put("rx",w[1]).put("baud",115200));System.out.println(l+"\tTX\t"+c);}
  static void rx(String l,Boards.Board b,List<Job.Out> o,List<Job.In> in,String type,String link)throws Exception{JSONObject c=base(b,"RX").put("inputs",new JSONArray()).put("outputs",Job.outputsJson(o,in,type,link,"00000001")).put("map",Job.mapJson("00000001",o,in));JSONObject a=Job.armJson("00000001",o,in);if(a!=null)c.put("arm",a);System.out.println(l+"\tRX\t"+c);}
  static List<Job.Out> outs(String type,int max,List<Integer> pins,List<Job.In> in){List<Job.Out> r=new ArrayList<>();int n=0;List<String> ids=new ArrayList<>(Arrays.asList(Job.outputs(type)));if(type.endsWith("own"))for(Job.In i:in)ids.add("x"+i.ch);for(String id:ids){if(n>=max)break;Job.Out o=Job.Out.make(id,"Output "+n);o.ch=n+1;o.pin=pins.get(n++);o.low=false;o.by.addAll(Job.usual(o,in,type));if(id.startsWith("x"))o.by.add(Integer.parseInt(id.substring(1)));r.add(o);}return r;}
  // Library items by name, on the S3's pins
  static Job.In li(String name,int ch,Boards.Board s){Job.In i=Job.In.make(Library.id(false,name),null);i.ch=ch;i.pin=Job.pins(s,false).get(ch-1);return i;}
  static Job.Out lo(String name,int ch,Boards.Board s,Integer... by){Job.Out o=Job.Out.make(Library.id(true,name),null);o.ch=ch;o.pin=Job.pins(s,true).get(ch-1);o.low=false;o.by.addAll(Arrays.asList(by));return o;}
  static void must(boolean c,String why)throws Exception{if(!c)throw new Exception(why);}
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
    // Item 18: switch behaviour faults, and item 17 auto-off, item 21 starter protection
    List<Job.In> tr=ins("trailer",16,pi);tx("S trailer",s,tr,"trailer");rx("S trailer",s,outs("trailer",16,po,tr),tr,"trailer","air");
    for(Job.Out o:outs("trailer",16,po,tr))must(!o.flash(),"trailer "+o.name+" flashes on top of the feed");
    List<Job.In> li=new ArrayList<>();
    Job.In hz=li("Hazard switch",1,s);must(hz.type.equals("lat"),"hazard switch latched");hz.type="tog";li.add(hz);   // a toggle, as boards set up before
    li.add(li("Left indicator button",2,s));li.add(li("Right indicator button",3,s));li.add(li("Start button",4,s));li.add(li("Brake switch",5,s));
    li.add(li("Motion sensor",6,s));li.add(li("Winch in button",7,s));li.add(li("Winch out button",8,s));
    Job.In gr=li("Heated grips button",9,s);must(gr.auto==1800,"grips auto-off");gr.auto=2;li.add(gr);
    Job.In il=li("Interior light switch",10,s);must(il.type.equals("lat")&&il.auto==600,"interior light switch");il.auto=2;li.add(il);
    Job.In op=li("Oil pressure switch",11,s);must(!op.nc,"oil pressure switch closed = no pressure");li.add(op);
    must(li.get(1).auto==20&&li.get(4).auto==0&&li.get(3).auto==0,"usual auto-off");
    must(li("Motion sensor",1,s).nc&&li("Door contact",1,s).nc&&Job.In.make("door",null).nc&&Job.In.make("tamper",null).nc,"alarm sensors normally closed");
    must(li("Light switch",1,s).type.equals("lat")&&Job.In.make("light",null).type.equals("lat")&&li("Shed light switch",1,s).type.equals("lat"),"switches latched");
    must(!li("Heated grips button",1,s).flashes()&&li("Left indicator button",1,s).flashes(),"flash timing only where it flashes");
    List<Job.Out> lo=new ArrayList<>();
    lo.add(lo("Left indicators",1,s,1,2));lo.add(lo("Right indicators",2,s,1,3));
    Job.Out st=lo("Starter relay",3,s,4);st.run=11;lo.add(st);
    lo.add(lo("Brake light",4,s,5));Job.Out sb=lo("Strobe light",5,s,6);sb.tail=5;lo.add(sb);
    lo.add(lo("Winch in",6,s,7));lo.add(lo("Winch out",7,s,8));lo.add(lo("Heated grips",8,s,9));lo.add(lo("Interior light",9,s,10));
    must(st.crank()&&lo("Generator start relay",1,s).crank(),"library starters");
    must(Job.choices(st,li).size()==1&&Job.choices(st,Arrays.asList(li("Key in crank position",1,s))).size()==1,"library start buttons run a starter");
    must(Job.problem(lo,li,"lora")!=null,"library starter over LoRa allowed");
    must(Job.problem(lo,li,"air")==null,"S lib problem");
    must(Job.runSignals(li).size()==1&&!Job.runWhenOn(op),"run signal");
    tx("S lib",s,li,"car");rx("S lib",s,lo,li,"car","air");
    // the same with a hazard switch that stays put (held hazards)
    hz.type="lat";rx("S libheld",s,lo,li,"car","air");hz.type="tog";
    // A whole vehicle with a cable: the starter gets its limit; not on other jobs
    JSONArray oj=Job.outputsJson(outs("pump",16,po,ins("pump",16,pi)),ins("pump",16,pi),"pump","air","00000001");
    for(int k=0;k<oj.length();k++)must(!oj.optJSONObject(k).has("crank_ms"),"crank limit off vehicles");
  }
}
