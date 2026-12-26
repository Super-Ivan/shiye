package cn.shiye.reader;

import java.io.IOException;
import java.net.*;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLException;

/** 公网只接受已配对 Hub 下发的阅读端点。地址和端点凭据不得混用。 */
final class RoutePolicy {
    static final int LAN=0, DIRECT=1, BACKUP=2;
    private static final String ITEM="items/[0-9a-f]{32}";
    private static final String DOMAIN="(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}";
    final String direct,backup,directToken,backupToken;
    final boolean signed,manage,accountRead;

    RoutePolicy(String direct,String backup,String directToken,String backupToken) throws IOException {
        this(direct,backup,directToken,backupToken,false);
    }
    RoutePolicy(String direct,String backup,String directToken,String backupToken,boolean signed) throws IOException {
        this(direct,backup,directToken,backupToken,signed,false);
    }
    RoutePolicy(String direct,String backup,String directToken,String backupToken,boolean signed,boolean manage) throws IOException {
        this(direct,backup,directToken,backupToken,signed,manage,true);
    }
    RoutePolicy(String direct,String backup,String directToken,String backupToken,
                boolean signed,boolean manage,boolean accountRead) throws IOException {
        this.manage=signed&&manage;
        this.accountRead=this.manage&&accountRead;
        this.signed=signed;
        this.direct=endpoint(direct);
        this.backup=backup.isEmpty()?"":endpoint(backup);
        if(!validToken(directToken)||(backup.isEmpty()?!backupToken.isEmpty():!validToken(backupToken))
                ||this.direct.equals(this.backup)||directToken.equals(backupToken))throw new IOException();
        this.directToken=directToken;
        this.backupToken=backupToken;
    }

    // 服务器反代走 HTTP 时不发送长期口令。使用最终传输的路径和正文原始字节。
    static String proof(String token,String stamp,String origin,String method,String path,byte[] body)
            throws java.security.GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA256");
        byte[] key=MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        mac.init(new SecretKeySpec(key,"HmacSHA256"));
        mac.update((stamp+"\n"+origin+"\n"+method+"\n/api/v1/"+path+"\n").getBytes(StandardCharsets.UTF_8));
        StringBuilder value=new StringBuilder("Shiye1 ").append(stamp).append('.');
        for(byte b:mac.doFinal(body))value.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        return value.toString();
    }

    // 游标只在同一网络及同一可见范围内接续，绝不混合内网、远程列表。
    static boolean samePageScope(long firstNetwork,long network,boolean firstRemote,boolean remote){
        return firstNetwork==network&&firstRemote==remote;
    }

    static boolean canSwitch(String path,String method){
        // 旧 Hub 兼容 cache/check，但其批次可能含仅在内网可见的文章编号。
        return !path.equals("cache/check")&&allowed(path,method);
    }

    private static boolean validToken(String token){return token.matches("[a-zA-Z0-9_-]{43}");}
    private static String endpoint(String raw) throws IOException {
        try{
            URI u=new URI(raw).parseServerAuthority();
            int port=u.getPort();
            if("https".equalsIgnoreCase(u.getScheme()) && u.getHost()!=null
                    && u.getRawUserInfo()==null && u.getRawQuery()==null && u.getRawFragment()==null
                    && ("".equals(u.getRawPath())||"/".equals(u.getRawPath()))
                    && port!=0 && port<=65535 && !u.getRawAuthority().endsWith(":")){
                String host=u.getHost().toLowerCase(Locale.ROOT);
                if(host.matches(DOMAIN))return "https://"+host+(port<0||port==443?"":":"+port);
            }
        }catch(URISyntaxException ignored){}
        throw new IOException();
    }

    // 仅可通过单次端到端加密会话执行，不增加普通远程 HTTP 路由。
    static boolean accountRoute(String path,String method){
        if("POST".equals(method))return "unread".equals(path);
        if("PATCH".equals(method))return path.matches(ITEM+"/state");
        if(!"GET".equals(method))return false;
        if(path.matches("reports/[0-9a-f]{32}"))return true;
        return allowed(path,method)&&(path.equals("sources")||path.equals("items")||path.startsWith("items?")
                ||path.matches(ITEM)||path.equals("widget/highlights")||path.startsWith("widget/highlights?"));
    }
    boolean accountRequest(String path,String method){
        return accountRead&&accountRoute(path,method);
    }
    static boolean catalogWrite(String path,String method){
        return ("POST".equals(method)&&path.matches("source-groups/edit|sources|sources/[1-9][0-9]{0,9}/edit|discover"))
                ||("PATCH".equals(method)&&path.matches("sources/[1-9][0-9]{0,9}"));
    }
    static boolean personal(String path,String method){
        if(path.startsWith("self/")){
            if(method.equals("GET"))return path.equals("self/profile")||path.equals("self/grants");
            return method.equals("POST")&&path.matches("self/(profile/(export|close)|grants(/[a-f0-9]{32})?|site-channels/[1-9][0-9]{0,9})");
        }
        if(path.startsWith("account/"))return accountRoute(path.substring(8),method)||catalogWrite(path.substring(8),method);
        return ("session".equals(path)&&"DELETE".equals(method))
                ||("sources".equals(path)&&("GET".equals(method)||"POST".equals(method)))
                ||("PATCH".equals(method)&&path.matches("sources/[1-9][0-9]{0,9}"))
                ||("POST".equals(method)&&path.matches("hot-boards|subscription-share|discover|sources/resolve|sources/[1-9][0-9]{0,9}/edit|source-groups/(edit|rename)"));
    }

    static boolean allowed(String path,String method){
        if("POST".equals(method))return "cache/check".equals(path);
        if("PATCH".equals(method))return path.matches(ITEM+"/state");
        if(!"GET".equals(method)||path.indexOf('#')>=0||path.indexOf('\\')>=0
                ||path.indexOf('\n')>=0||path.indexOf('\r')>=0)return false;
        return path.equals("session")||path.equals("sources")||path.equals("items")||path.startsWith("items?")
                ||path.equals("widget/highlights")||path.startsWith("widget/highlights?")
                ||path.matches(ITEM+"(/images/[1-9][0-9]{0,9}/(0|[1-9][0-9]{0,3}))?");
    }

    static boolean publicV6(InetAddress address){
        if(!(address instanceof Inet6Address))return false;
        byte[] b=address.getAddress();
        // 只用全球单播，排除文档、6to4 和 Teredo 网段。
        return (b[0]&0xe0)==0x20 && !(b[0]==0x20&&(b[1]==2||b[1]==1&&
                (b[2]==0&&b[3]==0||b[2]==0x0d&&b[3]==(byte)0xb8)));
    }

    static final class DirectDns extends NoRouteToHostException {}
    static void requireDirect(InetAddress[] addresses) throws NoRouteToHostException {
        // 直连域名应只有 AAAA 记录。双栈手机若解析到 IPv4，不向该主机发起 TCP。
        if(addresses.length==0)throw new DirectDns();
        for(InetAddress address:addresses)if(!publicV6(address))throw new DirectDns();
    }

    static boolean unreachable(Throwable error){
        boolean network=false;
        for(Throwable e=error;e!=null;e=e.getCause()){
            if(e instanceof SSLException||e instanceof java.security.GeneralSecurityException
                    ||e instanceof SecurityException||e instanceof ProtocolException)return false;
            if(e instanceof UnknownHostException||e instanceof NoRouteToHostException
                    ||e instanceof ConnectException||e instanceof SocketTimeoutException)network=true;
        }
        return network;
    }

    static final class Attempt {
        final int route;
        boolean sent;
        Attempt(int route){this.route=route;}
    }
    interface Exchange<T> { T fetch(Attempt attempt) throws Exception; }

    static <T> T run(int first,int last,Exchange<T> exchange) throws Exception {
        for(int route=first;;route++){
            Attempt a=new Attempt(route);
            try{return exchange.fetch(a);}
            catch(Exception e){
                if(route>=last||a.sent||!unreachable(e))throw e;
            }
        }
    }

    // 公网登录只证明了公网入口。Hub 返回的 LAN 字段用于手动切换和证书绑定，
    // 不能因为新网络是 Wi-Fi 或刚才手动检查了 LAN，就向它发送自动请求。
    static int automatic(int login,int recent,int last,boolean skipLan){
        if(last==LAN)return LAN;
        if(recent>=DIRECT&&recent<=last)return recent;
        if(login==BACKUP&&last==BACKUP)return BACKUP;
        return login!=LAN||skipLan?DIRECT:LAN;
    }

    static <T> T selected(int first,int last,boolean automatic,Exchange<T> exchange)throws Exception{
        if(!automatic||first!=BACKUP)return run(first,last,exchange);
        // 从备用线路登录或近期只有备用可用时，仍允许在发送前回到同站直连。
        Attempt backup=new Attempt(BACKUP);
        try{return exchange.fetch(backup);}
        catch(Exception e){
            if(backup.sent||!unreachable(e))throw e;
            return exchange.fetch(new Attempt(DIRECT));
        }
    }

    /** 成功记录仅适用于同一绑定与网络。无记录时由登录入口决定首选。 */
    static final class Recent {
        private int route;
        private long network,until;
        private String binding="";
        synchronized void remember(int value,String key,long handle,long now){
            if(value!=route||network!=handle||!key.equals(binding)||now>=until)until=now+25000;
            binding=key;network=handle;route=value;
        }
        synchronized int first(String key,long handle,long now){
            return key.equals(binding)&&handle==network&&now<until?route:LAN;
        }
        synchronized void invalidate(String key,long handle){
            if(key.equals(binding)&&handle==network)until=0;
        }
    }
}
