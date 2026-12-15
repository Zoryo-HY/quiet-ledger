package com.zoryo.quietledger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商户名到分类的映射。纯本地规则，不联网。
 *
 * 分类分两类性质：必需（吃饭、交通、住、话费、日用、医疗）和非必需（购物、娱乐、学习、人情）。
 * 这样一眼就能看出哪些钱是躲不掉的，哪些是自己花出去的。
 *
 * 匹配用「最长关键词优先」，不是按顺序撞第一个。
 * 所以「美团单车」会落到交通（4 字命中），不会被「美团」抢到吃饭（2 字）。
 */
public final class Rules {

    public static final String OTHER = "其他";
    /** 转账、还款这类不算支出 */
    public static final String TRANSFER = "资金往来";

    public static final class Cat {
        public final String name;
        public final boolean need;
        public final String glyph;
        public final int bg;
        public final int fg;

        Cat(String name, boolean need, String glyph, int bg, int fg) {
            this.name = name;
            this.need = need;
            this.glyph = glyph;
            this.bg = bg;
            this.fg = fg;
        }
    }

    private static final List<Cat> CATS = new ArrayList<>();
    private static final Map<String, Cat> BY_NAME = new HashMap<>();
    /** 关键词 -> 分类，最长命中优先 */
    private static final Map<String, String> KEY = new LinkedHashMap<>();

    static {
        add("吃饭", true, "饭", 0xFFFFF1EC, 0xFFC05621,
                "美团|饿了么|外卖|瑞幸|星巴克|库迪|麦当劳|肯德基|kfc|mcdonald|汉堡王|必胜客|德克士|华莱士|海底捞|火锅|烧烤|串串|麻辣烫|米线|拉面|面馆|沙县|黄焖鸡|螺蛳粉|牛肉面|小吃|快餐|食堂|餐厅|饭店|酒楼|早餐|午餐|晚餐|夜宵|奶茶|蜜雪|喜茶|茶百道|古茗|沪上阿姨|霸王茶姬|奈雪|书亦|益禾堂|咖啡|面包|蛋糕|烘焙|饼|粥|包子|饺子|生煎|水果|果蔬|菜市场|买菜|生鲜|食品|清真|零食|food|cafe|coffee");
        add("交通", true, "行", 0xFFEAF2FF, 0xFF2B5FA8,
                "地铁|公交|轨道交通|滴滴|花小猪|曹操|t3出行|高德打车|首汽|出租车|网约车|打车|顺风车|加油|中国石化|中石化|中国石油|中石油|壳牌|充电桩|停车|高速|etc|单车|哈啰|青桔|美团单车|共享|12306|铁路|高铁|火车|动车|机票|航空|航班|机场|车票|船票|地铁卡|公交卡|保养|洗车|修车|违章|年检|车险|etc.");
        add("居住", true, "住", 0xFFE9F7F1, 0xFF0E7D5B,
                "房租|租房|租金|押金|物业费|物业|水费|电费|燃气|煤气|天然气|暖气|取暖|公寓|中介|房东|水电|装修|家具|家居|家政|保洁");
        add("通讯", true, "讯", 0xFFE7F5F8, 0xFF2E7D8F,
                "中国移动|中国联通|中国电信|移动|联通|电信|广电|话费|流量|宽带|网费|5g|充值话费|手机费");
        add("日用", true, "用", 0xFFEFF3E5, 0xFF5C6B2E,
                "超市|便利店|全家|7-11|711|罗森|便利蜂|美宜佳|沃尔玛|大润发|永辉|盒马|华润万家|物美|家乐福|丹尼斯|胖东来|日用品|百货|洗护|洗发|沐浴|牙膏|纸巾|抽纸|清洁|洗衣|干洗|理发|剪发|美容美发|药店日用|五金|杂货|菜篮子");
        add("医疗", true, "医", 0xFFFFECEF, 0xFFB03A48,
                "医院|人民医院|中心医院|附属医院|药房|药店|大药房|医药|诊所|卫生院|卫生室|挂号|门诊|急诊|住院|体检|口腔|牙科|牙医|眼科|骨科|中医|针灸|康复|医疗|疾控|疫苗|保健");
        add("购物", false, "购", 0xFFFDF3E3, 0xFF9A6A16,
                "淘宝|天猫|京东|拼多多|唯品会|闲鱼|得物|抖音商城|快手小店|苏宁|国美|商城|旗舰店|专卖店|优衣库|名创优品|小米|华为|荣耀|苹果|apple|store|数码|手机|耳机|笔记本|相机|家电|电器|服装|服饰|鞋|运动户外|箱包|美妆|护肤|化妆品|屈臣氏|丝芙兰|母婴|玩具|乐高|宠物|鲜花|家纺|珠宝|眼镜");
        add("娱乐", false, "娱", 0xFFF1EDFF, 0xFF5B43A8,
                "爱奇艺|腾讯视频|优酷|芒果tv|哔哩|b站|bilibili|网易云|qq音乐|酷狗|酷我|喜马拉雅|会员|订阅|游戏|steam|epic|米哈游|原神|王者荣耀|点券|电影|影城|影院|ktv|演出|演唱会|话剧|票务|大麦|猫眼|淘票票|剧本杀|密室|桌游|台球|棋牌|健身|健身房|游泳|球馆|滑雪|露营|旅游|门票|景区|酒店|民宿");
        add("学习", false, "学", 0xFFE8F1F8, 0xFF3B6E8F,
                "图书|书店|当当|新华书店|文具|晨光|打印|复印|课程|培训|考试|报名费|学费|网课|教育|学院|大学|讲座|资料|四六级|考研|题库|自习");
        add("人情", false, "情", 0xFFFFEDF3, 0xFFB0466A,
                "红包|礼金|随礼|份子|礼物|礼品|花店|打赏|捐款|公益|孝敬|给爸妈");

        // 兜底分类不在关键词表里，命中不到就是它
        Cat other = new Cat(OTHER, false, "其", 0xFFF3F5F8, 0xFF5A6472);
        CATS.add(other);
        BY_NAME.put(OTHER, other);
    }

    private Rules() {
    }

    private static void add(String name, boolean need, String glyph, int bg, int fg, String keys) {
        Cat c = new Cat(name, need, glyph, bg, fg);
        CATS.add(c);
        BY_NAME.put(name, c);
        for (String k : keys.split("\\|")) {
            String kk = k.trim().toLowerCase();
            if (!kk.isEmpty()) KEY.put(kk, name);
        }
    }

    /** 按最长关键词命中，命中不到归入其他 */
    public static String classify(String merchant, String channel) {
        String s = (merchant == null ? "" : merchant).toLowerCase();
        String best = null;
        int bestLen = 0;
        for (Map.Entry<String, String> e : KEY.entrySet()) {
            String k = e.getKey();
            if (k.length() > bestLen && s.contains(k)) {
                best = e.getValue();
                bestLen = k.length();
            }
        }
        return best == null ? OTHER : best;
    }

    public static List<Cat> all() {
        return CATS;
    }

    /**
     * 商户归一：把「星巴克(万达店)」「星巴克（郑州二七店）」「星巴克有限公司」算成同一家。
     * 只做两件事——砍掉括号里的门店信息、砍掉结尾的公司后缀。不敢再狠：
     * 「京东-自营」「京东-超市」这种一砍就成一家，会把两个类目的账混到一起。
     */
    public static String brandOf(String m) {
        if (m == null) return "";
        String s = m.trim();
        s = s.replaceAll("[（(][^）)]{0,24}[）)]", "");
        s = s.replaceAll("(有限责任公司|股份有限公司|有限公司|分公司|分店|门店)$", "");
        s = s.replaceAll("\\s+", "");
        return s.isEmpty() ? m.trim() : s;
    }

    /** 列表里显示的商户名。认不出来的不硬充商户，直接说「商户未知」 */
    public static String merchantLabel(String m) {
        return merchantUnknown(m) ? "商户未知" : m.trim();
    }

    /**
     * 这个名字其实是渠道，不是商户。
     *
     * <p>微信付款通知经常只写「微信支付」，银行短信只写「中国农业银行」——这两句话里没有商户，
     * 以前直接把它当商户名记下来，界面上看起来像一家店，统计时也是一家店。
     * 这是把「不知道」伪装成「知道」，比留白更坏。
     *
     * <p>注意这只是**展示层**的判断，库里存的原始名字不动：诊断、去重、回填都还要用它。
     */
    public static boolean merchantUnknown(String m) {
        if (m == null) return true;
        String s = m.trim();
        if (s.isEmpty()) return true;
        // 刻意不用「字数少就算未知」：「京东」「淘宝」「美团」都是两三个字，但它们是真正的商户
        if (s.contains("支付") || s.contains("银行卡") || s.contains("云闪付")) return true;
        if (s.contains("消费") || s.contains("转账") || s.contains("付款")) return true;
        if (s.endsWith("银行")) return true;
        return s.equals("微信") || s.equals("支付宝") || s.equals("余额宝") || s.equals("零钱通");
    }

    /** 商户名质量：0 未知、1 低质量、2 有效。等级高的可以覆盖等级低的 */
    public static final int Q_UNKNOWN = 0;
    public static final int Q_WEAK = 1;
    public static final int Q_OK = 2;

    /**
     * 这个名字有多可信。
     *
     * <p>为什么需要它：v1.8.3 只判断了「是不是未知」，于是账单上的
     * 「财付通-某某」「××网络技术有限公司」会被当成有效名字，
     * 反而把原来的「商户未知」换成一个更难看、更没信息量的东西。
     *
     * <p>三条边界，都是踩过的坑：
     * <ul>
     *   <li>不用「字数少就低质量」——「京东」「淘宝」「美团」是两三个字，但它们是真商户。</li>
     *   <li>不因为含「有限公司」就判低质量——很多正规商户的注册名就是这样。</li>
     *   <li>「财付通」是通道，不一定是实际收款的商户。</li>
     * </ul>
     *
     * <p>注意：这个函数**只看字符串**，所以它给不出「高可信」那一级——
     * 「来自官方账单」是来源属性，由 {@code merchant_src=1} 表达，不在这里重复建模。
     */
    public static int merchantQuality(String m) {
        if (merchantUnknown(m)) return Q_UNKNOWN;
        String s = m.trim();
        // 通道/聚合支付/技术服务商：名字看着像公司，其实不是那家店。
        // 含这些词一律降级，宁可少补一次，也别把「瑞幸咖啡」换成「财付通-瑞幸咖啡」。
        for (String k : PLATFORM_WORDS) {
            if (s.contains(k)) return Q_WEAK;
        }
        // 去掉公司后缀后只剩一两个字，等于没告诉你去了哪家店
        String bare = brandOf(s);
        if (bare.length() <= 2 && s.length() > bare.length()) return Q_WEAK;
        return Q_OK;
    }

    /** 看着像名字、其实只是收单通道或技术方 */
    private static final String[] PLATFORM_WORDS = {
            "财付通", "支付平台", "网络技术", "信息服务", "信息技术", "电子商务",
            "聚合支付", "快捷支付", "银联", "收单", "通联", "汇付", "拉卡拉"
    };

    /** 用于「改分类」的选择列表 */
    public static String[] names() {
        String[] a = new String[CATS.size()];
        for (int i = 0; i < CATS.size(); i++) a[i] = CATS.get(i).name;
        return a;
    }

    public static Cat cat(String name) {
        Cat c = BY_NAME.get(name);
        return c == null ? BY_NAME.get(OTHER) : c;
    }

    public static boolean isNeed(String category) {
        return cat(category).need;
    }

    public static String glyph(String category) {
        return cat(category).glyph;
    }

    public static int color(String category) {
        return cat(category).bg;
    }

    public static int colorOfGlyph(String category) {
        return cat(category).fg;
    }
}