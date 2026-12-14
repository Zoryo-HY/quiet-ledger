package com.zoryo.quietledger;

/**
 * 商户名到分类的映射。纯本地规则，不联网。
 */
public final class Rules {

    private static final String[][] TABLE = {
            // 餐饮
            {"餐饮", "瑞幸|星巴克|麦当劳|肯德基|汉堡王|必胜客|美团|饿了么|食堂|餐厅|饭|面馆|火锅|烧烤|咖啡|奶茶|蜜雪|喜茶|茶百道|古茗|便利店|food|kfc|mcdonald|starbucks"},
            // 交通
            {"交通", "地铁|公交|滴滴|高德|曹操|t3|出租车|打车|加油|中石化|中石油|高铁|12306|航空|机票|单车|哈啰|青桔|停车|etc"},
            // 购物
            {"购物", "淘宝|天猫|京东|拼多多|唯品会|超市|百货|优衣库|名创|小米|华为|apple|苏宁|国美|商城"},
            // 通讯
            {"通讯", "移动|联通|电信|话费|宽带|流量"},
            // 娱乐
            {"娱乐", "爱奇艺|腾讯视频|优酷|芒果|b站|哔哩|网易云|qq音乐|酷狗|会员|游戏|电影|影城|ktv|票务|steam"},
            // 居住
            {"居住", "房租|租金|物业|水费|电费|燃气|暖气|公寓|中介"},
            // 医疗
            {"医疗", "医院|药|诊所|挂号|体检|口腔|眼科"},
            // 学习
            {"学习", "图书|书店|当当|文具|打印|复印|课程|培训|考试|学费"},
    };

    private Rules() {
    }

    public static String classify(String merchant, String channel) {
        String s = (merchant == null ? "" : merchant).toLowerCase();
        for (String[] row : TABLE) {
            String[] keys = row[1].split("\\|");
            for (String k : keys) {
                if (!k.isEmpty() && s.contains(k)) {
                    return row[0];
                }
            }
        }
        if (channel != null && channel.contains("微信")) {
            return "其他";
        }
        return "其他";
    }

    /** 分类图标里显示的字 */
    public static String glyph(String category) {
        if (category == null) return "其";
        switch (category) {
            case "餐饮": return "餐";
            case "交通": return "交";
            case "购物": return "购";
            case "通讯": return "通";
            case "娱乐": return "娱";
            case "居住": return "住";
            case "医疗": return "医";
            case "学习": return "学";
            default: return "其";
        }
    }

    /** 图标底色，浅色系，和整体配色一致 */
    public static int color(String category) {
        if (category == null) return 0xFFF3F5F8;
        switch (category) {
            case "餐饮": return 0xFFFFF1EC;
            case "交通": return 0xFFEAF2FF;
            case "购物": return 0xFFFDF3E3;
            case "通讯": return 0xFFEAF2FF;
            case "娱乐": return 0xFFF1EDFF;
            case "居住": return 0xFFE9F7F1;
            case "医疗": return 0xFFFFECEF;
            case "学习": return 0xFFEFF3E5;
            default: return 0xFFF3F5F8;
        }
    }

    public static int colorOfGlyph(String category) {
        if (category == null) return 0xFF5A6472;
        switch (category) {
            case "餐饮": return 0xFFC05621;
            case "交通": return 0xFF2B5FA8;
            case "购物": return 0xFF9A6A16;
            case "通讯": return 0xFF2B5FA8;
            case "娱乐": return 0xFF5B43A8;
            case "居住": return 0xFF0E7D5B;
            case "医疗": return 0xFFB03A48;
            case "学习": return 0xFF5C6B2E;
            default: return 0xFF5A6472;
        }
    }
}