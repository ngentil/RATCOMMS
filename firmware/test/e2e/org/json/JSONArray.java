package org.json;
import java.util.*;
public class JSONArray {
  final List<Object> l=new ArrayList<>(); public JSONArray(){} public JSONArray(Collection<?> c){l.addAll(c);}
  public JSONArray put(Object o){l.add(o);return this;} public int length(){return l.size();}
  public Object get(int i){return l.get(i);} public Object opt(int i){return i<l.size()?l.get(i):null;} public int optInt(int i){return ((Number)l.get(i)).intValue();} public JSONObject optJSONObject(int i){Object o=opt(i);return o instanceof JSONObject?(JSONObject)o:null;} public String optString(int i){return l.get(i).toString();}
  public JSONObject getJSONObject(int i)throws JSONException{Object o=l.get(i);if(!(o instanceof JSONObject))throw new JSONException("not an object");return (JSONObject)o;}
  public String toString(){StringJoiner j=new StringJoiner(",","[","]");for(Object o:l)j.add(JSONObject.v(o));return j.toString();}
}
