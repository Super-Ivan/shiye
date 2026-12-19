package cn.shiye.reader;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 仅重建公开用户名和消息号，不把原文内的参数交给外部应用。 */
final class TelegramLink {
    private static final Pattern PUBLIC=Pattern.compile(
            "/(?:s/)?([A-Za-z][A-Za-z0-9_]{3,31})(?:/([1-9][0-9]{0,9}))?/?");
    private static final Pattern HOST=Pattern.compile(
            "(?:www\\.)?(?:t\\.me|telegram\\.me)(?::443)?",Pattern.CASE_INSENSITIVE);

    static String parse(String raw){
        if(raw==null||raw.length()>2048)return null;
        URI uri;
        try{uri=URI.create(raw);}catch(IllegalArgumentException invalid){return null;}
        if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getRawAuthority()==null||
                !HOST.matcher(uri.getRawAuthority()).matches())return null;
        Matcher path=PUBLIC.matcher(uri.getRawPath());
        if(!path.matches())return null;
        String name=path.group(1),post=path.group(2);
        switch(name.toLowerCase(Locale.ROOT)){
            case "login": case "joinchat": case "addlist": case "share": case "proxy":
            case "socks": case "confirmphone": case "addstickers": case "addemoji":
            case "addtheme": case "setlanguage": case "invoice": case "giftcode":
            case "boost": case "contact": case "folder": case "resolve": case "privatepost":
            case "send": case "settings": case "premium": case "stars": case "instantview":
                return null;
        }
        if(post==null&&uri.getRawQuery()!=null)return null;
        if(post!=null&&Long.parseLong(post)>Integer.MAX_VALUE)return null;
        return "tg://resolve?domain="+name+(post==null?"":"&post="+post);
    }
}
