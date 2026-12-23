package cn.shiye.reader;

import org.json.JSONObject;

/** 只呈现约定的状态，不直接向用户展示上游响应。 */
final class SourceStatus {
    static String explain(String code){
        return switch(code){
            case "pending" -> "待验证";
            case "timeout","TimeoutError" -> "来源响应超时";
            case "rate_limited","http_429" -> "来源限流，请稍后再试";
            case "auth_required","http_401","http_403" -> "来源拒绝公开访问，请确认内容已公开";
            case "guest_unavailable" -> "X 公开访问暂不可用，请稍后重试";
            case "empty_feed" -> "尚未读到公开内容";
            case "invalid_feed","not_feed" -> "订阅格式异常，请核对地址";
            case "quota_exceeded" -> "已达个人配额，请在「连接」查看用量";
            default -> "来源暂不可用，请稍后再试";
        };
    }
    static boolean waiting(JSONObject source){
        return source.optBoolean("enabled")&&"pending".equals(source.optString("status"));
    }
    static boolean awaitingContent(JSONObject source){
        return source.optBoolean("enabled")&&"empty_feed".equals(source.optString("status"))&&
                source.optInt("failures",-1)==0&&source.optLong("last_success")==0;
    }
    static boolean failed(JSONObject source){
        if(!source.optBoolean("enabled")||waiting(source)||awaitingContent(source))return false;
        return switch(source.optString("status")){
            case "ok","paused" -> false;
            case "timeout","rate_limited","auth_required","unavailable","invalid_feed",
                 "quota_exceeded","empty_feed","guest_unavailable" -> true;
            default -> !source.optString("error").isEmpty();
        };
    }
    static String failure(String kind,Exception error){
        if(!(error instanceof Hub.Problem p))return Hub.message(error)+"。未确认保存，请先核对订阅列表。";
        if(p.status!=422)return Hub.message(error);
        if(!p.reason.isEmpty()&&!"unavailable".equals(p.reason)&&!"empty_feed".equals(p.reason))
            return explain(p.reason);
        return switch(kind){
            case "coolapk_user" -> "暂未取得酷安公开动态，请确认用户 UID 或稍后重试。";
            case "coolapk_topic" -> "暂未取得酷安公开讨论，请确认话题名或稍后重试。";
            case "x" -> "已识别 X 账号，暂未读到公开帖子。请确认账号公开，或稍后重试。";
            case "youtube" -> "已识别频道，暂未读到公开视频。请确认频道有公开投稿。";
            case "bili_dynamic" -> "暂未取得该旧订阅的公开动态，请稍后重试。";
            case "bili_video" -> "暂未取得公开视频，请确认该 UP 主有公开投稿。";
            default -> explain(p.reason);
        };
    }
}
