package cn.shiye.reader;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** 登录之前也能查看。只使用构建版本和随包文字，不读取设备身份或服务器配置。 */
final class ReaderHelp {
    private ReaderHelp(){}

    private static void section(Main m,LinearLayout body,String heading,String copy){
        m.gap(body,18);
        body.addView(m.text(heading,17,Main.GREEN,true));
        m.gap(body,5);
        body.addView(m.text(copy,15,Main.INK,false));
    }

    static void show(Main m){show(m,null);}
    static void show(Main m,Runnable leaveLogin){
        ScrollView scroll=new ScrollView(m);
        LinearLayout body=m.box(false);
        m.pad(body,24,12);
        scroll.addView(body);
        body.addView(m.text(m.getString(R.string.app_name)+"  "+BuildConfig.VERSION_NAME+
                "  ·  离线说明",14,Main.MUTED,false));
        section(m,body,"第一次连接",
                "保留预填地址，或填写域名、IP 和端口。用阅读账号登录，没有账号请点「注册账号」。私有站点的邀请码由管理员提供。\n\n"+
                "默认使用 HTTPS。也可手填 http://内网IP:18445 直连，仅限可信局域网，密码和内容为明文。管理员账号仅用于网页管理。");
        section(m,body,"切换账号与网络",
                "在「连接 → 切换账号」选择已记住的账号，或填写其他服务器地址。记住账号会加密保存授权，其他能使用本机的人也能免密切换。共用设备请取消记住。\n\n"+
                "公网登录后自动使用此 Hub 的公网线路。内网登录后可自动切到已配置的公网线路。账号登录后可在外阅读本人的订阅、日报和笔记。需要手动切换或检测时，打开「连接详情」。");
        section(m,body,"管理个人数据",
                "在「连接 → 个人数据与配额」查看用量、导出本人的资料。导出文件可能含私人文章，请妥善保管。普通账号注销后立即退出，7 天内可联系管理员恢复，主阅读账号不能自行注销。");
        section(m,body,"整理未读",
                "在「未读」点「筛选与整理」，按分组或来源筛选。勾选后点文章可继续选择，全选本页最多选取当前页的 30 篇，跨页最多 60 篇。刷新会保留仍在列表中的勾选，切换范围前会请你确认清除。确认后 60 秒内可在本设备撤销最近一批。收藏不会被取消。需要新版 Hub 与完整阅读权限。");
        section(m,body,"订阅、热榜和全部",
                "「订阅」显示订阅文章和 Agent 投递。「热榜」按平台列出前五名，点平台名看完整榜单，长按可收藏、复制和分享。想一起看，可在阅读页点栏目栏右侧的编辑按钮，添加「全部」并点完成。\n\n"+
                "以前导入的笔记仍可从「全部」或阅读页搜索中找到。列表仅显示已启用且有权查看的来源。");
        section(m,body,"订阅与 Agent 投递",
                "在「订阅源 → 发现」按分类、平台或关键词浏览本站公开目录。点开来源预览近期标题，选择分组或新建分组，确认订阅。添加后可在原卡片查看验证进度，有内容时点开首篇。需要服务器支持和管理权限。右上角搜索只查自己的订阅。\n\n"+
                "在「订阅源」选择「添加订阅 → 链接订阅」，粘贴公开主页或分享文案。识别后可修改名称。在下拉列表选择「平台热榜」管理榜单。分享码、OPML 文件和多个 RSS 地址请用「批量导入」，在「我的分组」中创建分组。\n\n"+
                "B 站新增订阅只收公开视频，已有动态订阅仍可管理。X 通过 FxEmbed 查询公开帖子，访客通道备用，不需要个人登录信息。默认不含回复和转发，可在添加或编辑时分别勾选。\n\n"+
                "酷安支持用户主页和话题链接。也可选「酷安用户」输入数字 UID，或选「酷安话题」输入话题名。酷安热榜默认关闭，可在「平台热榜」勾选。\n\n"+
                "暂时读不到内容时，可在支持的 Hub 上点「保存为待验证」，稍后在订阅列表查看结果。\n\n"+
                "接收私人日报请打开「订阅源 → 添加订阅 → Agent 投递 → 下一步」，按任务授权。配置含密钥，生成后 60 秒内可复制一次，只交给可信助手。投递按服务器设置使用内网或公网。\n\n"+
                "「我的投递」按最近收件排列个人和站点栏目。点「阅读」看文章，点「更多」查看助手和任务，编辑来源、设置桌面展示和超期提醒。旧版 Hub 的站点栏目仅支持查看。\n\n"+
                "个人授权可暂停收件，恢复后沿用原密钥。撤销会永久停用旧密钥并关闭桌面展示，已收文章保留。展开已撤销的栏目可重新授权，需把新配置交给助手。\n\n"+
                "个人授权默认超过 48 小时未收件时在「我的投递」提示，可调整或关闭。超期只反映收件情况，不能据此判断助手调度失败。站点授权由管理员维护，来源开关不能证明授权有效。");
        section(m,body,"桌面与外部链接",
                "桌面组件可能显示文章标题和来源，新版本 Hub 创建的个人投递默认允许展示，旧版默认隐藏。可按任务调整展示权限。已下载的副本不能远程擦除。\n\n"+
                "封面和正文配图由 Hub 加载，可在阅读设置中关闭。公开往期与原文可能访问外站或唤起其他应用。");
        section(m,body,"X 推荐",
                "长按底部「X 推荐」或打开内嵌 X 页的「更多」，可选择打开方式。隐藏入口后可在阅读设置中恢复。清除内嵌登录状态请在 X 页的「更多」中操作。");
        section(m,body,"登录遇到问题",
                "先核对地址和端口。自建服务器需要专用配置时，在登录页展开「高级设置」导入，请向管理员独立核对指纹。验证失败时请停止登录。\n\n"+
                "旧设备可在「高级设置」中使用内网配对码，10 分钟内有效。旧配对和自定义范围设备仍按原授权阅读。");
        section(m,body,"退出与忘记",
                "退出或切换账号会清除当前阅读缓存、本机位置和组件内容，服务器保留订阅、已读和收藏。忘记账号只清除本机授权。离线退出或忘记后，请到原 Hub 网页核对旧设备授权。");
        AlertDialog.Builder dialog=new AlertDialog.Builder(m).setTitle("帮助与关于").setView(scroll)
                .setPositiveButton("知道了",null);
        if(leaveLogin!=null&&!m.hub.paired()&&XPage.config(m).getInt("xMode",0)!=3)
            dialog.setNeutralButton("浏览 X",(d,i)->{
                leaveLogin.run();
                XPage.open(m);
            });
        dialog.show();
    }
}
