package cn.shiye.reader;

import java.io.*;
import java.net.*;
import java.security.cert.CertificateException;
import java.util.*;
import javax.net.ssl.*;

/** 仅合成域名、字节地址和连接结果。无需设备、DNS、密钥或实际连接。 */
public final class RoutePolicyCheck {
    private static final String V6="https://v6.example.org",CF="https://backup.example.org";
    private static final String A="a".repeat(43),B="b".repeat(43);
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void invalid(String direct,String backup,String a,String b){
        try{new RoutePolicy(direct,backup,a,b);throw new AssertionError();}
        catch(IOException expected){}
    }
    private static void noRetry(Exception error,boolean sent) throws Exception {
        try{
            RoutePolicy.run(0,2,a->{
                check(a.route==0);
                a.sent=sent;
                throw error;
            });
            throw new AssertionError();
        }catch(Exception e){check(e==error);}
    }
    public static void main(String[] args) throws Exception {
        check(!RoutePolicy.canSwitch("cache/check","POST"));
        check(RoutePolicy.canSwitch("items?filter=all","GET"));
        // 只允许内层已认证请求撤销自身，禁止裸 DELETE 或指定其他设备。
        check(RoutePolicy.personal("session","DELETE"));
        check(RoutePolicy.personal("sources/resolve","POST"));
        check(!RoutePolicy.personal("sources/resolve","GET"));
        check(!RoutePolicy.allowed("sources/resolve","POST"));
        check(!RoutePolicy.accountRoute("sources/resolve","POST"));
        for(String path:new String[]{"session/alice","session?id=2","devices","admin/devices","sources"})
            check(!RoutePolicy.personal(path,"DELETE"));
        check(!RoutePolicy.personal("session","POST"));
        check(RoutePolicy.samePageScope(10,10,true,true));
        check(RoutePolicy.samePageScope(10,10,false,false));
        check(!RoutePolicy.samePageScope(10,11,false,false));
        check(!RoutePolicy.samePageScope(10,10,false,true));
        check(!RoutePolicy.samePageScope(10,10,true,false));
        String id="b".repeat(32),report="reports/"+id;
        // 旧配置没有 account_read 字段，有签名且有本人管理权限时直接请求内层通道。
        RoutePolicy oldLogin=new RoutePolicy(V6,CF,A,B,true,true);
        for(String name:new String[]{"sources","items","items?q=DailyFixture&filter=all","items/"+id,
                report,"widget/highlights?mode=group&group_id="+id}){
            check(RoutePolicy.accountRoute(name,"GET"));
            check(oldLogin.accountRequest(name,"GET"));
            check(RoutePolicy.personal("account/"+name,"GET"));
            check(!RoutePolicy.allowed("account/"+name,"GET"));
            check(!new RoutePolicy(V6,CF,A,B,true,false).accountRequest(name,"GET"));
            check(!new RoutePolicy(V6,CF,A,B,false,true).accountRequest(name,"GET"));
            check(!new RoutePolicy(V6,CF,A,B,true,true,false).accountRequest(name,"GET"));
        }
        check(!RoutePolicy.allowed(report,"GET")&&!RoutePolicy.canSwitch(report,"GET"));
        check(RoutePolicy.personal("account/items/"+id+"/state","PATCH"));
        for(String name:new String[]{"session","admin/accounts","account/items","sources/1","mobile-config",
                "reports/a","reports/"+id+"/extra","reports/"+id+"?x=y","reports/../admin","items#test",
                "items?x=x#fragment","items/"+id+"/images/1/2","cache/check","items/"+id+"/state"})
            check(!RoutePolicy.personal("account/"+name,"GET"));
        for(String method:new String[]{"POST","PATCH","DELETE","HEAD"})
            check(!RoutePolicy.personal("account/"+report,method));
        for(String path:new String[]{"sources","sources/12/edit","source-groups/edit","discover"}){
            check(RoutePolicy.personal("account/"+path,"POST"));
            check(!RoutePolicy.allowed("account/"+path,"POST"));
        }
        check(RoutePolicy.personal("account/sources/1","PATCH"));
        check(RoutePolicy.personal("self/site-channels/10","POST"));
        for(String route:new String[]{"self/site-channels/0","self/site-channels/-1","self/site-channels/1?x=1",
                "account/source-groups/rename","account/admin/accounts","account/sources/1","account/../sources"})
            check(!RoutePolicy.personal(route,"POST"));
        check(!RoutePolicy.personal("account/session","DELETE"));
        String stamp="1710000000."+"0".repeat(32);
        check(RoutePolicy.proof(A,stamp,V6,"GET","items?q=x",new byte[0]).equals(
                "Shiye1 "+stamp+".f4d276f09551b94961ae0955d9fbdd18188c4ed1c6bc6b9050db2905e3170834"));
        for(String line:java.nio.file.Files.readAllLines(java.nio.file.Path.of("tests/mobile_routes.tsv"))){
            String[] spec=line.split(" ",3);
            check(RoutePolicy.allowed(spec[2],spec[1])==spec[0].equals("1"));
        }
        RoutePolicy direct=new RoutePolicy(V6+":8443/","",A,"");
        check(direct.direct.equals(V6+":8443")&&direct.backup.isEmpty());
        RoutePolicy both=new RoutePolicy(V6+":443",CF,A,B);
        check(both.direct.equals(V6)&&both.backup.equals(CF));
        for(String host:new String[]{"","http://v6.example.org","https://user@v6.example.org",
                V6+"/api",V6+"?key=sample",V6+"#fragment",V6+":",V6+":0",V6+":65536",
                "https://127.0.0.1","https://[::1]","https://localhost"})invalid(host,CF,A,B);
        invalid(V6,CF,A,A);invalid(V6,CF,A,"");invalid(V6,"",A,B);invalid(V6,V6+":443",A,B);
        invalid(V6,CF,"short",B);invalid(V6,CF,A,"!".repeat(43));

        String item="items/"+"a".repeat(32);
        for(String path:new String[]{"session","sources","items","items?filter=all",item,
                item+"/images/1/2","widget/highlights?mode=picks"})check(RoutePolicy.allowed(path,"GET"));
        for(String path:new String[]{"mobile-config","pair","sync","reports/sample","items/../admin",
                "items?query=test#fragment","sources/1","items/%2F","cache/check",item+"/state",
                item+"/images/0/3",item+"/images/2/03"})
            check(!RoutePolicy.allowed(path,"GET"));
        check(RoutePolicy.allowed(item+"/state","PATCH")&&RoutePolicy.allowed("cache/check","POST"));
        check(!RoutePolicy.allowed("session","DELETE")&&!RoutePolicy.allowed("sources","POST")
                &&!RoutePolicy.allowed("pair","POST")&&!RoutePolicy.allowed("refresh","POST"));

        byte[] global=new byte[16];global[0]=0x26;global[1]=1;global[15]=1;
        InetAddress good=InetAddress.getByAddress(global);
        RoutePolicy.requireDirect(new InetAddress[]{good});
        try{
            RoutePolicy.requireDirect(new InetAddress[]{good,InetAddress.getByAddress(new byte[]{(byte)192,0,2,1})});
            throw new AssertionError();
        }catch(RoutePolicy.DirectDns expected){check(RoutePolicy.unreachable(expected));}
        try{
            RoutePolicy.requireDirect(new InetAddress[]{InetAddress.getByAddress(new byte[]{28,0,0,1})});
            throw new AssertionError("IPv4 alias used for IPv6");
        }catch(RoutePolicy.DirectDns expected){check(RoutePolicy.unreachable(expected));}
        for(byte[] ip:new byte[][]{new byte[4],new byte[16],{(byte)192,0,2,1},
                {(byte)0xfe,(byte)0x80,0,0,0,0,0,0,0,0,0,0,0,0,0,1},
                {(byte)0xfd,0,0,0,0,0,0,0,0,0,0,0,0,0,0,1},
                {0x20,1,0x0d,(byte)0xb8,0,0,0,0,0,0,0,0,0,0,0,1}})
            check(!RoutePolicy.publicV6(InetAddress.getByAddress(ip)));
        // 模拟系统连接实际落到 IPv4 时，禁止开始 TLS 或发送令牌。
        Socket wrong=new Socket(){
            @Override public InetAddress getInetAddress(){return InetAddress.getLoopbackAddress();}
        };
        try{
            new RouteSocketFactory(null).createSocket(wrong,"v6.example.org",443,true);
            throw new AssertionError();
        }catch(NoRouteToHostException expected){check(wrong.isClosed());}

        List<Integer> order=new ArrayList<>();
        int end=RoutePolicy.run(0,2,a->{
            order.add(a.route);
            if(a.route==0)throw new ConnectException();
            if(a.route==1)throw new UnknownHostException();
            return a.route;
        });
        check(end==2&&order.equals(List.of(0,1,2)));
        check(RoutePolicy.run(0,2,a->a.route)==0);
        check(RoutePolicy.run(0,2,a->{if(a.route==0)throw new SocketTimeoutException();return a.route;})==1);
        noRetry(new IOException("authorization"),false);
        noRetry(new SSLHandshakeException("invalid"),false);
        noRetry(new IOException(new CertificateException()),false);
        noRetry(new SSLException(new SocketTimeoutException()),false);
        noRetry(new ProtocolException(),false);
        noRetry(new SocketTimeoutException(),true);
        noRetry(new ConnectException(),true);
        RoutePolicy.Recent recent=new RoutePolicy.Recent();
        recent.remember(2,"first",10,100L);
        check(recent.first("first",10,200L)==2&&recent.first("first",11,200L)==0);
        check(recent.first("next",10,200L)==0);
        recent.remember(2,"first",10,24000L);
        check(recent.first("first",10,25200L)==0);
        // 公网登录后在新网络、记录失效或用户退出固定内网时都不能自动试 LAN。
        check(RoutePolicy.automatic(1,recent.first("first",11,200L),2,false)==1);
        check(RoutePolicy.automatic(2,recent.first("first",10,25200L),2,false)==2);
        check(RoutePolicy.automatic(2,0,1,false)==1);
        check(RoutePolicy.automatic(1,2,2,false)==2);
        check(RoutePolicy.automatic(0,0,2,false)==0);
        check(RoutePolicy.automatic(0,0,2,true)==1);
        check(RoutePolicy.automatic(0,0,0,true)==0);
        order.clear();
        check(RoutePolicy.selected(2,2,true,a->{
            order.add(a.route);
            if(a.route==2)throw new ConnectException();
            return a.route;
        })==1&&order.equals(List.of(2,1)));
        for(int mode=0;mode<3;mode++){
            boolean manual=mode==0,sent=mode==1;
            Exception failure=mode==2?new SSLHandshakeException("certificate"):new SocketTimeoutException();
            try{
                RoutePolicy.selected(2,2,!manual,a->{
                    check(a.route==2);a.sent=sent;throw failure;
                });
                throw new AssertionError();
            }catch(Exception e){check(e==failure);}
        }
        check(RoutePolicy.personal("discover","POST"));
        check(!RoutePolicy.personal("discover","GET")&&!RoutePolicy.allowed("discover","POST"));
        check(!RoutePolicy.accountRoute("discover","POST")&&!RoutePolicy.personal("discover/1","POST"));
        check(RoutePolicy.accountRoute("unread","POST")&&RoutePolicy.personal("account/unread","POST"));
        check(!RoutePolicy.allowed("unread","POST")&&!RoutePolicy.personal("unread","POST"));
        check(!RoutePolicy.accountRoute("unread","GET")&&!RoutePolicy.accountRoute("unread?id=1","POST"));
        System.out.println("RoutePolicyCheck OK");
    }
}
