package cn.shiye.reader;

import java.io.IOException;
import java.net.*;
import javax.net.ssl.SSLSocketFactory;

/** 直连只在已连到公网 IPv6 的 TCP 上启动系统 TLS，域名、SNI 与主机名验证保持不变。 */
final class RouteSocketFactory extends SSLSocketFactory {
    private final SSLSocketFactory system;
    RouteSocketFactory(SSLSocketFactory system){this.system=system;}
    @Override public String[] getDefaultCipherSuites(){return system.getDefaultCipherSuites();}
    @Override public String[] getSupportedCipherSuites(){return system.getSupportedCipherSuites();}

    @Override public Socket createSocket(Socket socket,String host,int port,boolean close) throws IOException {
        if(!RoutePolicy.publicV6(socket.getInetAddress())){
            socket.close();
            throw new NoRouteToHostException();
        }
        return system.createSocket(socket,host,port,close);
    }
    // 只支持 HttpsURLConnection 先建立 TCP 再封装的路径，不能绕过实际目标地址检查。
    @Override public Socket createSocket() throws IOException {throw new NoRouteToHostException();}
    @Override public Socket createSocket(String host,int port) throws IOException {throw new NoRouteToHostException();}
    @Override public Socket createSocket(String host,int port,InetAddress local,int bind) throws IOException {throw new NoRouteToHostException();}
    @Override public Socket createSocket(InetAddress host,int port) throws IOException {throw new NoRouteToHostException();}
    @Override public Socket createSocket(InetAddress host,int port,InetAddress local,int bind) throws IOException {throw new NoRouteToHostException();}
}
