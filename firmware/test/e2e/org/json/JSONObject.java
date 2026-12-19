package org.json;
import java.util.*;
public class JSONObject {
  final LinkedHashMap<String,Object> m=new LinkedHashMap<>();
  public JSONObject(){}
  public JSONObject(String s)throws JSONException{P p=new P(s);Object o=p.val();if(!(o instanceof JSONObject))throw new JSONException("not an object");m.putAll(((JSONObject)o).m);}
  public JSONObject put(String k,Object v)throws JSONException{if(v==null)m.remove(k);else m.put(k,v);return this;}
  public JSONObject put(String k,boolean v)throws JSONException{m.put(k,v);return this;}
  public boolean has(String k){return m.containsKey(k);} public Object remove(String k){return m.remove(k);}
  public Object opt(String k){return m.get(k);} public Object get(String k)throws JSONException{Object o=m.get(k);if(o==null)throw new JSONException("no "+k);return o;}
  public Iterator<String> keys(){return new ArrayList<>(m.keySet()).iterator();} public static String[] getNames(JSONObject j){return j.m.keySet().toArray(new String[0]);}
  public String getString(String k)throws JSONException{return get(k).toString();} public int getInt(String k)throws JSONException{return ((Number)get(k)).intValue();}
  public JSONObject getJSONObject(String k)throws JSONException{Object o=get(k);if(!(o instanceof JSONObject))throw new JSONException(k+" not an object");return (JSONObject)o;}
  public JSONArray getJSONArray(String k)throws JSONException{Object o=get(k);if(!(o instanceof JSONArray))throw new JSONException(k+" not an array");return (JSONArray)o;}
  public String optString(String k){return optString(k,"");} public String optString(String k,String d){Object o=m.get(k);return o==null?d:o.toString();}
  public long optLong(String k){return optLong(k,0);} public long optLong(String k,long d){Object o=m.get(k);return o instanceof Number?((Number)o).longValue():d;}
  public int optInt(String k){return optInt(k,0);} public int optInt(String k,int d){Object o=m.get(k);return o instanceof Number?((Number)o).intValue():d;}
  public double optDouble(String k){return optDouble(k,Double.NaN);} public double optDouble(String k,double d){Object o=m.get(k);return o instanceof Number?((Number)o).doubleValue():d;}
  public boolean optBoolean(String k){return optBoolean(k,false);} public boolean optBoolean(String k,boolean d){Object o=m.get(k);return o instanceof Boolean?(Boolean)o:d;}
  public JSONArray optJSONArray(String k){Object o=m.get(k);return o instanceof JSONArray?(JSONArray)o:null;} public JSONObject optJSONObject(String k){Object o=m.get(k);return o instanceof JSONObject?(JSONObject)o:null;}
  static String v(Object o){if(o instanceof String)return "\""+((String)o).replace("\\","\\\\").replace("\"","\\\"")+"\"";if(o instanceof Double&&(Double)o==Math.rint((Double)o))return String.valueOf(((Double)o).longValue());return String.valueOf(o);}
  public String toString(){StringJoiner j=new StringJoiner(",","{","}");m.forEach((k,x)->j.add("\""+k+"\":"+v(x)));return j.toString();}
  /** Just enough of a parser for the tests: what toString writes. */
  static class P{final String s;int i;P(String s){this.s=s;}
    void ws(){while(i<s.length()&&Character.isWhitespace(s.charAt(i)))i++;}
    Object val()throws JSONException{ws();char c=s.charAt(i);
      if(c=='{'){i++;JSONObject o=new JSONObject();ws();if(s.charAt(i)=='}'){i++;return o;}for(;;){ws();String k=(String)val();ws();i++;o.m.put(k,val());ws();if(s.charAt(i++)=='}')return o;}}
      if(c=='['){i++;JSONArray a=new JSONArray();ws();if(s.charAt(i)==']'){i++;return a;}for(;;){a.l.add(val());ws();if(s.charAt(i++)==']')return a;}}
      if(c=='"'){StringBuilder b=new StringBuilder();i++;for(;;){char x=s.charAt(i++);if(x=='"')return b.toString();if(x=='\\'){x=s.charAt(i++);if(x=='u'){b.append((char)Integer.parseInt(s.substring(i,i+4),16));i+=4;continue;}b.append(x=='n'?'\n':x=='t'?'\t':x);}else b.append(x);}}
      if(s.startsWith("true",i)){i+=4;return true;}if(s.startsWith("false",i)){i+=5;return false;}if(s.startsWith("null",i)){i+=4;return null;}
      int st=i;while(i<s.length()&&"+-.eE0123456789".indexOf(s.charAt(i))>=0)i++;String n=s.substring(st,i);if(n.isEmpty())throw new JSONException("bad json at "+st);
      if(n.contains(".")||n.contains("e")||n.contains("E"))return Double.parseDouble(n);long L=Long.parseLong(n);return L==(int)L?(Object)(int)L:(Object)L;}}
}
