package com.omnia.backend.service.impl;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
public final class PushRules {
 /**
  * How long a notice may still reach the phone. A sleeping phone can be off Google's push connection for half an
  * hour or more (seen: 11:01-11:31, a new order at 11:12 was lost with the former 90 seconds). The app also drops
  * a message after the "expires" sent with it, so both use this value; its own account check covers sign-outs.
  */
 static final Duration DELIVERY_WINDOW=Duration.ofHours(12);
 public static boolean quiet(boolean enabled,int start,int end,String zone,Instant now){if(!enabled)return false;int m=now.atZone(ZoneId.of(zone)).getHour()*60+now.atZone(ZoneId.of(zone)).getMinute();return start<end?m>=start&&m<end:m>=start||m<end;}
 public static void validateTime(int start,int end,String zone){if(start<0||start>1439||end<0||end>1439||start==end)throw new IllegalArgumentException("Invalid quiet hours");try{ZoneId.of(zone);}catch(Exception e){throw new IllegalArgumentException("Invalid time zone");}}
 static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
 static boolean secretMatches(String secret,String hash){return MessageDigest.isEqual(hash(secret).getBytes(StandardCharsets.US_ASCII),hash.getBytes(StandardCharsets.US_ASCII));}
 private PushRules(){}
}
