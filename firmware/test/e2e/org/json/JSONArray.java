package org.json;
import java.util.*;
public class JSONArray {
  final List<Object> l=new ArrayList<>(); public JSONArray(){} public JSONArray(Collection<?> c){l.addAll(c);}
  public JSONArray put(Object o){l.add(o);return this;} public int length(){return l.size();}
  public Object get(int i){return l.get(i);} public int optInt(int i){return ((Number)l.get(i)).intValue();} public JSONObject optJSONObject(int i){return (JSONObject)l.get(i);} public String optString(int i){return l.get(i).toString();}
  public String toString(){StringJoiner j=new StringJoiner(",","[","]");for(Object o:l)j.add(JSONObject.v(o));return j.toString();}
}
