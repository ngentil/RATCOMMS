package org.json;
import java.util.*;
public class JSONObject {
  final LinkedHashMap<String,Object> m=new LinkedHashMap<>();
  public JSONObject put(String k,Object v)throws JSONException{if(v==null)m.remove(k);else m.put(k,v);return this;}
  public boolean has(String k){return m.containsKey(k);} 
  public String optString(String k){return optString(k,"");} public String optString(String k,String d){Object o=m.get(k);return o==null?d:o.toString();}
  public int optInt(String k){return optInt(k,0);} public int optInt(String k,int d){Object o=m.get(k);return o instanceof Number?((Number)o).intValue():d;}
  public double optDouble(String k){return optDouble(k,Double.NaN);} public double optDouble(String k,double d){Object o=m.get(k);return o instanceof Number?((Number)o).doubleValue():d;}
  public boolean optBoolean(String k){return optBoolean(k,false);} public boolean optBoolean(String k,boolean d){Object o=m.get(k);return o instanceof Boolean?(Boolean)o:d;}
  public JSONArray optJSONArray(String k){Object o=m.get(k);return o instanceof JSONArray?(JSONArray)o:null;} public JSONObject optJSONObject(String k){Object o=m.get(k);return o instanceof JSONObject?(JSONObject)o:null;}
  static String v(Object o){if(o instanceof String)return "\""+((String)o).replace("\\","\\\\").replace("\"","\\\"")+"\"";if(o instanceof Double&&(Double)o==Math.rint((Double)o))return String.valueOf(((Double)o).longValue());return String.valueOf(o);}
  public String toString(){StringJoiner j=new StringJoiner(",","{","}");m.forEach((k,x)->j.add("\""+k+"\":"+v(x)));return j.toString();}
}
