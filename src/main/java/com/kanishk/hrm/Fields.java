package com.kanishk.hrm;

import java.time.*;
import java.util.*;
import java.net.URI;
import java.math.BigDecimal;

public class Fields extends LinkedHashMap<String,Object> {
    public String text(String key) {
        Object value=get(key);
        if (!(value instanceof String) || ((String)value).isBlank()) throw new IllegalArgumentException(key);
        return ((String)value).trim();
    }
    public String optional(String key){
        Object value=get(key);
        if(value==null)return null;
        if(!(value instanceof String))throw new IllegalArgumentException(key);
        String trimmed=((String)value).trim();
        return trimmed.isEmpty()?null:trimmed;
    }
    public String email(){String email=text("email").toLowerCase(Locale.ROOT); if(!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new IllegalArgumentException("email"); return email;}
    public String choice(String key,String... allowed){String value=text(key).toUpperCase(Locale.ROOT); if(!List.of(allowed).contains(value)) throw new IllegalArgumentException(key);return value;}
    public UUID id(String key){return UUID.fromString(text(key));}
    public UUID optionalId(String key){String v=optional(key);return v==null?null:UUID.fromString(v);}
    public LocalDate date(String key){return LocalDate.parse(text(key));}
    public LocalDate optionalDate(String key){String v=optional(key);return v==null?null:LocalDate.parse(v);}
    public OffsetDateTime instant(String key){return OffsetDateTime.parse(text(key));}
    public long number(String key,long min,long max){
        Object raw=get(key);
        if(raw==null)throw new IllegalArgumentException(key);
        long value=new BigDecimal(String.valueOf(raw).trim()).longValueExact();
        if(value<min || value>max)throw new IllegalArgumentException(key);
        return value;
    }
    public Long optionalNumber(String key,long min,long max){
        Object raw=get(key);
        if(raw==null || (raw instanceof String && ((String)raw).isBlank()))return null;
        long value=new BigDecimal(String.valueOf(raw).trim()).longValueExact();
        if(value<min || value>max)throw new IllegalArgumentException(key);
        return value;
    }
    public BigDecimal decimal(String key,BigDecimal min,BigDecimal max){
        Object raw=get(key);
        if(raw==null)throw new IllegalArgumentException(key);
        BigDecimal value=new BigDecimal(String.valueOf(raw).trim());
        if((min!=null && value.compareTo(min)<0) || (max!=null && value.compareTo(max)>0))throw new IllegalArgumentException(key);
        return value;
    }
    public BigDecimal optionalDecimal(String key,BigDecimal min,BigDecimal max,BigDecimal fallback){
        Object raw=get(key);
        if(raw==null || (raw instanceof String && ((String)raw).isBlank()))return fallback;
        return decimal(key,min,max);
    }
    public boolean bool(String key){if(!(get(key) instanceof Boolean))throw new IllegalArgumentException(key);return (boolean)get(key);}
    public boolean optionalBool(String key,boolean fallback){
        Object raw=get(key);
        if(raw==null)return fallback;
        if(!(raw instanceof Boolean))throw new IllegalArgumentException(key);
        return (boolean)raw;
    }
    public String url(String key){URI uri=URI.create(text(key));if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null)throw new IllegalArgumentException(key);return uri.toString();}
}
