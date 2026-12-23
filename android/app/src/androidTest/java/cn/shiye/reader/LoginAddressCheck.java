package cn.shiye.reader;

import static cn.shiye.reader.LoginPage.Mode.*;

final class LoginAddressCheck {
    static void run(){
        String lan="https://192.168.1.2:18443",direct="https://reader.example.org:19093";
        String custom="https://custom.example.org:8443",empty="https://127.0.0.1:18443";
        for(LoginPage.Mode mode:new LoginPage.Mode[]{LOGIN,REGISTER}){
            expect(direct,LoginPage.initialAddress(mode,false,lan,lan,direct));
            expect(direct,LoginPage.initialAddress(mode,false,empty,empty,direct));
            expect(custom,LoginPage.initialAddress(mode,true,custom,lan,direct));
            expect(custom,LoginPage.initialAddress(mode,false,custom,lan,direct));
            expect("192.168.1.2",LoginPage.initialAddress(mode,true,lan,lan,direct));
            expect(lan,LoginPage.initialAddress(mode,false,lan,lan,""));
            expect("",LoginPage.initialAddress(mode,false,empty,empty,""));
        }
        expect("192.168.1.2",LoginPage.initialAddress(PAIR,false,lan,lan,direct));
    }
    private static void expect(String expected,String actual){
        if(!expected.equals(actual))throw new AssertionError("login address "+actual);
    }
}
