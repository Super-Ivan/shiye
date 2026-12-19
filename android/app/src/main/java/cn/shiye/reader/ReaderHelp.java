package cn.shiye.reader;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** 配对之前也能查看。只使用构建版本和随包文字，不读取设备身份或服务器配置。 */
final class ReaderHelp {
    private ReaderHelp(){}

    private static void section(Main m,LinearLayout body,String heading,String copy){
        m.gap(body,18);
        body.addView(m.text(heading,17,Main.GREEN,true));
        m.gap(body,5);
        body.addView(m.text(copy,15,Main.INK,false));
    }

    static void show(Main m){
        ScrollView scroll=new ScrollView(m);
        LinearLayout body=m.box(false);
        m.pad(body,24,12);
        scroll.addView(body);
        body.addView(m.text(m.getString(R.string.app_name)+"  "+BuildConfig.VERSION_NAME+
                "  ·  离线说明",14,Main.MUTED,false));
        section(m,body,"第一次连接",
                "先连家庭网络。家庭预配置版核对预填地址即可，通用版请填写管理员提供的 Hub HTTPS 地址和端口。\n\n"+
                "点「使用账号密码登录」输入管理员提供的账号和密码。也可在浏览器登录家庭 Hub，点「配对手机」。回到拾页输入 8 位配对码，10 分钟内只能用一次。不要转发配对码。");
        section(m,body,"切换账号",
                "在家庭网络打开「连接 → 切换账号」，重新输入账号和密码。验证成功后才切换，手机只保留当前账号，不保存密码。旧缓存、正文位置和组件内容会清除。请登录原账号管理页撤销旧设备授权。X 登录需单独清除。");
        section(m,body,"导入自签名服务器配置",
                "在可信设备上从 Hub 网页下载服务器配置，在配对页点「导入服务器配置」。通过独立渠道向管理员核对证书指纹。" +
                "地址或指纹不符时请停止配对。");
        section(m,body,"在外面阅读",
                "在家配对后自动同步现有和新增订阅，无需逐一选择。管理页设定的设备限制仍然有效。自动模式优先家庭内网，其次 IPv6，最后尝试备用域名。" +
                "远程只显示获准的订阅，可同步已读和收藏。管理订阅和配对仍需回到家庭网络。");
        section(m,body,"连接不上怎么办",
                "先检查网络，再核对服务器地址和端口。配对码过期就重新生成。已配对时，可在「连接 → 连接与桌面检查」查看连接情况。" +
                "遇到证书或授权错误，请联系管理员核对。");
        section(m,body,"共享阅读和桌面组件",
                "同一 Hub 的同一账号会在设备间同步订阅、已读和收藏。桌面组件可能显示已启用来源的名称和文章标题，其他看到屏幕的人也能读到。" +
                "可切换组件分组，或移除组件。");
        section(m,body,"图片和外部链接",
                "列表缩略图和公开往期可能直接访问外站，普通订阅正文配图经 Hub 获取。可在阅读设置关闭配图。" +
                "打开原文可能访问原网站或唤起其他应用。公开往期不会同步到 Hub 的已读和收藏。");
        section(m,body,"退出和更换服务器",
                "同一台 Hub 在「连接 → 切换线路」选择域名。新地址可在「更换服务器或重新配对」输入，成功后才替换当前配对。Hub 会保留订阅、已读和收藏。退出会清除这台手机上的阅读缓存和文章内的位置。离线时若只清除本机数据，请在原 Hub 的「管理已配对设备」撤销旧授权。" +
                "内嵌 X 登录需在 X 页的「更多」中单独清除。");
        new AlertDialog.Builder(m).setTitle("帮助与关于").setView(scroll)
                .setPositiveButton("知道了",null).show();
    }
}
