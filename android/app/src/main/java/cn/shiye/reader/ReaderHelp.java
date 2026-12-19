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
                "填写管理员提供的内网 IP 或已开通的公网域名，可带端口。IP 默认使用 HTTPS 18443，域名默认使用 HTTPS 443。预配置版可直接核对预填地址。\n\n"+
                "在「连接」查看个人配额。连接内网后，打开「个人数据与配额」下的网页入口，以本人阅读账号导出资料。普通账号注销后立即退出，7 天内可联系管理员恢复。主阅读账号受保护。\n\n"+
                "没有阅读账号时点「注册账号」。私有站点向管理员索取邀请码，开放站点可留空。注册后自动登录，已有账号可直接用密码登录。管理员请在管理页登录。\n\n"+
                "也可以在内网管理页点「配对手机」，在 App 点「使用配对码」。8 位码仅可使用一次，10 分钟内有效。");
        section(m,body,"切换账号",
                "在「连接 → 切换账号」选择已记住的账号，或输入新账号和服务器。先验证授权，成功后才清除旧缓存、正文位置和组件内容。"+
                "记住账号只加密保存设备授权，不保存密码。其他能使用本机的人也可免密切换。共享设备请取消记住，使用后退出。忘记账号只清除本机记录，服务器授权请在管理页撤销。");
        section(m,body,"导入服务器配置",
                "自签名服务器或通用安装包可从内网管理页下载配置，在登录页导入。请向管理员独立核对证书指纹，地址或指纹不符时停止登录。公网登录需有匹配的服务器证书。");
        section(m,body,"选择线路",
                "通常无需手动更换。可在「连接 → 连接详情」选择已验证的线路，或重新检测连接。更新配置需在内网进行，到期也可重新登录。自动模式优先内网，其次 IPv6，最后尝试备用域名。切换网络不改变账号。使用阅读账号登录后，在内外网都可以阅读自己的普通订阅、日报和笔记，并同步已读和收藏。旧配对或指定范围的设备仍按原授权阅读。配对码仅限内网使用。");
        section(m,body,"管理我的订阅",
                "打开「订阅源」，点「＋ 添加订阅」或「批量导入 RSS」。在订阅列表中可编辑、暂停或归档来源，也可按个人习惯分组。变更会同步到同账号的设备。远程只读时，请连接内网管理订阅。");
        section(m,body,"连接不上怎么办",
                "先检查网络，再核对服务器地址和端口。配对码过期就重新生成。在「连接」查看当前线路与提示，在详情中可重新检测。" +
                "遇到证书或授权错误，请联系管理员核对。");
        section(m,body,"阅读同步和桌面组件",
                "同一 Hub 的同一账号会在设备间同步订阅、已读和收藏。桌面组件可能显示已启用来源的名称和文章标题，其他看到屏幕的人也能读到。" +
                "个人投递默认不上桌面。可在内网网页按任务开启，或在手机上切换组件分组、移除组件。");
        section(m,body,"图片和外部链接",
                "列表缩略图和公开往期可能直接访问外站，普通订阅正文配图经 Hub 获取。可在阅读设置关闭配图。" +
                "打开原文可能访问原网站或唤起其他应用。公开往期不会同步到 Hub 的已读和收藏。");
        section(m,body,"退出和更换服务器",
                "新服务器地址可在「切换账号」中输入。Hub 会保留订阅、已读和收藏。退出会清除这台手机上的阅读缓存和文章内的位置。离线时若只清除本机数据，请在原 Hub 的「管理已配对设备」撤销旧授权。" +
                "内嵌 X 登录需在 X 页的「更多」中单独清除。");
        new AlertDialog.Builder(m).setTitle("帮助与关于").setView(scroll)
                .setPositiveButton("知道了",null).show();
    }
}
