package cn.shiye.reader;

import java.util.Arrays;
import org.json.JSONArray;

/** 在现有合成账号的私有分组布局上验证。不会读写凭据或联网。 */
final class SectionNamesCheck {
    static void verify(ReadingSections model,String key){
        ReadingSections.NameScope verified=new ReadingSections.NameScope("A","route",42,Hub.AUTO,true);
        model.verifyNames(verified);
        try{
            for(int n=0;n<3;n++){
                if(!model.keepNames("A","route",42,Hub.AUTO,true)||!"PrivateAlias".equals(model.label(key)))
                    throw new AssertionError("complete session lost its column titles");
            }
            if(model.keepNames("B","route",42,Hub.AUTO,true)||
                model.keepNames("A","other",42,Hub.AUTO,true)||
                model.keepNames("A","route",43,Hub.AUTO,true)||
                model.keepNames("A","route",42,RoutePolicy.LAN,true)||
                model.keepNames("A","route",42,Hub.AUTO,false))
                throw new AssertionError("column scope crossed a boundary");
            model.forgetScope();
            if(model.keepNames("A","route",42,Hub.AUTO,true))throw new AssertionError("scope after pause");
            model.verifyNames(verified);
            model.revealNames(false);
            if(model.keepNames("A","route",42,Hub.AUTO,true)||!"我的分组".equals(model.label(key)))
                throw new AssertionError("scope after denial");
            model.revealNames(true);
            if(model.keepNames("A","route",42,Hub.AUTO,true))throw new AssertionError("title without scope");
            if(new ReadingSections.NameScope("A","route",0,Hub.AUTO,true).matches("A","route",0,Hub.AUTO,true))
                throw new AssertionError("unknown network");
            if(!ReadingSections.emptyHint("hot").contains("榜单")||
                model.titles.containsKey("knowledge")||
                !ReadingSections.emptyHint(key).equals("没有匹配的内容"))
                throw new AssertionError("column guidance");
            var keys=model.titles.keySet();
            if(!ReadingSections.layout(null,keys).equals(Arrays.asList("following","unread","video","hot"))||
               !ReadingSections.layout(new JSONArray().put("knowledge"),keys).equals(Arrays.asList("all"))||
               !ReadingSections.layout(new JSONArray().put(key).put("knowledge").put("hot"),keys).equals(Arrays.asList(key,"all","hot"))||
               !ReadingSections.layout(new JSONArray().put("knowledge").put(key).put("all"),keys).equals(Arrays.asList(key,"all"))||
               !ReadingSections.layout(new JSONArray().put("all").put("video"),keys).equals(Arrays.asList("all","video")))
                throw new AssertionError("default and upgraded layouts");
        }finally{model.revealNames(false);}
    }
}
