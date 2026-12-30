#!/usr/bin/env python3
"""Golden 325-case Mandarin Pinyin regression benchmark suites (public everyday test cases only)."""

# Format: (raw_pinyin, expected_word) or (raw_pinyin, expected_word, prev_chinese_ctx)

SUITE_2CHAR_COMMON = [
    ("huoguo", "火锅"), ("naicha", "奶茶"), ("kafei", "咖啡"), ("zhaji", "炸鸡"),
    ("shaokao", "烧烤"), ("waimai", "外卖"), ("kuaidi", "快递"), ("xiaban", "下班"),
    ("jiaban", "加班"), ("fangjia", "放假"), ("dagong", "打工"), ("chifan", "吃饭"),
    ("heshui", "喝水"), ("shuijiao", "睡觉"), ("xizao", "洗澡"), ("huijia", "回家"),
    ("qianbao", "钱包"), ("shouji", "手机"), ("diannao", "电脑"), ("erji", "耳机"),
    ("chongdian", "充电"), ("weixin", "微信"), ("pengyou", "朋友"), ("tongshi", "同事"),
    ("laoban", "老板"), ("kaixin", "开心"), ("nanguo", "难过"), ("shengqi", "生气"),
    ("haipa", "害怕"), ("wuliao", "无聊"), ("ganga", "尴尬"), ("lihai", "厉害"),
    ("gaoxiao", "搞笑"), ("keai", "可爱"), ("piaoliang", "漂亮"), ("mafan", "麻烦"),
    ("suibian", "随便"), ("haode", "好的"), ("meishi", "没事"), ("duide", "对的"),
    ("shide", "是的"), ("bushi", "不是"), ("keyi", "可以"), ("zhidao", "知道"),
    ("juede", "觉得"), ("xihuan", "喜欢"), ("taoyan", "讨厌"), ("wangji", "忘记"),
    ("jide", "记得"), ("shangwu", "上午"), ("daojia", "到家"), ("yixia", "一下"),
    ("yibian", "一遍"), ("buzao", "不早"), ("ganma", "干嘛"), ("haoba", "好吧"),
    ("suanle", "算了"), ("kuaidian", "快点"), ("wandian", "晚点"), ("zaodian", "早点"),
]

SUITE_FUZZY_PROTECT = [
    ("xianmu", "羡慕", "我很"), ("yiyan", "一眼", "看了"), ("fansi", "烦死", ""),
    ("zijie", "字节", "一个"), ("zhiji", "知己", "难得"), ("jisu", "激素", ""),
    ("zisi", "自私", ""), ("shengzi", "绳子", ""), ("fangxian", "防线", ""),
    ("fengxi", "缝隙", ""), ("zhabeng", "炸崩", ""), ("fanshi", "凡是", ""),
    ("gengju", "更具", ""), ("zici", "自此", ""), ("yinyu", "阴雨", ""),
    ("xianza", "闲杂", ""), ("rensheng", "人生", ""), ("shiji", "实际", ""),
    ("shan", "山", ""), ("chong", "重", ""), ("zhai", "摘", ""),
    ("zhui", "追", ""), ("beng", "崩", ""), ("chen", "陈", ""),
    ("huang", "黄", ""), ("reng", "仍", ""), ("zhuo", "着", ""),
    ("zeng", "曾", ""), ("chai", "拆", ""), ("kang", "抗", ""),
    ("chan", "产", ""), ("zang", "藏", ""), ("ning", "宁", ""),
    ("kuang", "框", ""), ("heng", "亨", ""), ("sang", "桑", ""),
    ("weng", "翁", ""), ("seng", "僧", ""),
    ("zongnansan", "钟南山", ""), ("sicahai", "什刹海", ""), ("busi", "不是", ""),
    ("zongguo", "中国", ""), ("sehui", "社会", ""), ("cufang", "厨房", ""),
    ("rengongzinen", "人工智能", ""),
]

SUITE_2PLUS2_VS_L2 = [
    ("tebieshiyong", "特别使用"), ("dajiafengge", "大家风格"), ("gongsibufen", "公司部分"),
    ("jichuwanquan", "基础完全"), ("meiyouruhe", "没有如何"), ("ganggangdaojia", "刚刚到家"),
    ("mingtianxiaban", "明天下班"), ("jintianjiaban", "今天加班"), ("wanshanghuijia", "晚上回家"),
    ("xianzaikaishi", "现在开始"), ("mashangchufa", "马上出发"), ("yiqichifan", "一起吃饭"),
    ("qukanhuoguo", "去看火锅"), ("mailekafei", "买了咖啡"), ("shoujimeidian", "手机没电"),
    ("weixinfani", "微信发你"), ("laobankaixin", "老板开心"), ("pengyoujiehun", "朋友结婚"),
    ("tianqitaire", "天气太热"), ("jintianfangjia", "今天放假"), ("shijianbuzao", "时间不早"),
    ("yijingxiaban", "已经下班"), ("haixiangshuijiao", "还想睡觉"), ("buxiangdagong", "不想打工"),
    ("qianbaomeiqian", "钱包没钱"), ("jintianwanshang", "今天晚上"), ("mingtianshangwu", "明天上午"),
    ("meiyoubanfa", "没有办法"), ("meiyoushijian", "没有时间"), ("kanyixia", "看一下"),
    ("dengwoyixia", "等我一下"), ("geiwofayixia", "给我发一下"), ("zhegezenmeyang", "这个怎么样"),
    ("zhenhaochi", "真好吃"), ("taikaixinle", "太开心了"), ("niyaobuyao", "你要不要"),
    ("wozainali", "我在哪里"), ("wobuxiangqu", "我不想去"), ("yijinghaole", "已经好了"),
    ("haiyaodeng", "还要等"), ("buhaochifan", "不好吃饭"), ("nidechuxian", "你的出现"),
    ("fazhanxuqiu", "发展需求"), ("shenghuozhiqian", "生活之前"), ("ruheyuedu", "如何阅读"),
    ("jishujingli", "技术经理"), ("woquchifan", "我去吃饭"), ("niyaoquna", "你要去哪"),
    ("dengwohuilai", "等我回来"), ("wogangqichuang", "我刚起床"),
]

SUITE_IDIOMS_PROPER = [
    ("buhaoyisi", "不好意思"), ("momingqimiao", "莫名其妙"), ("kezhouqiujian", "刻舟求剑"),
    ("sugeladi", "苏格拉底"), ("aiyinsitan", "爱因斯坦"), ("shichahai", "什刹海"),
    ("yingweida", "英伟达"), ("zijietiaodong", "字节跳动"), ("rengongzhineng", "人工智能"),
    ("bengbu", "蚌埠"), ("bilu", "秘鲁"), ("masike", "马斯克"),
    ("zhongnanshan", "钟南山"), ("qiaobusi", "乔布斯"), ("telangpu", "特朗普"),
    ("zhugeliang", "诸葛亮"), ("pengyouquan", "朋友圈"), ("chongdianbao", "充电宝"),
    ("shenfenzheng", "身份证"), ("beijingdaxue", "北京大学"), ("qinghuadaxue", "清华大学"),
    ("bingmayong", "兵马俑"), ("jialilve", "伽利略"), ("nikesong", "尼克松"),
    ("chaliangyong", "查良镛"), ("saiwengshima", "塞翁失马"), ("xuenongyushui", "血浓于水"),
    ("wulumuqi", "乌鲁木齐"), ("huhehaote", "呼和浩特"), ("xishuangbanna", "西双版纳"),
    ("yingyezhizhao", "营业执照"), ("liangzijisuan", "量子计算"), ("gerensuodeshui", "个人所得税"),
    ("caozuoxitong", "操作系统"), ("zhifubao", "支付宝"), ("xiaohongshu", "小红书"),
    ("bilibili", "哔哩哔哩"),
    ("yuanshen", "原神"), ("gongwuyuan", "公务员"), ("chengxuyuan", "程序员"),
    ("gongchengshi", "工程师"), ("bingqilin", "冰淇淋"), ("qiaokeli", "巧克力"),
    ("shujuxian", "数据线"), ("chongdianqi", "充电器"),
]

SUITE_PARTIAL_PREFIX = [
    ("wanshan", "晚上"), ("weixi", "微信"), ("xihua", "喜欢"), ("zhida", "知道"),
    ("kaixi", "开心"), ("dianna", "电脑"), ("shuiji", "睡觉"), ("pengy", "朋友"),
    ("buhaoy", "不好意思"), ("buhaoyi", "不好意思"), ("mingtia", "明天"), ("jint", "今天"),
    ("huog", "火锅"), ("naic", "奶茶"), ("xiaba", "下班"), ("jiaba", "加班"),
    ("fangji", "放假"), ("chifa", "吃饭"), ("hesh", "喝水"), ("huiji", "回家"),
    ("qianb", "钱包"), ("shouj", "手机"), ("chongdi", "充电"), ("laoba", "老板"),
    ("tongs", "同事"), ("nangu", "难过"), ("shengq", "生气"), ("haip", "害怕"),
    ("wulia", "无聊"), ("gangg", "刚刚"), ("lih", "厉害"), ("piaolia", "漂亮"),
    ("mafa", "麻烦"), ("suibia", "随便"), ("shenm", "什么"), ("zenm", "怎么"),
    ("shijia", "时间"), ("went", "问题"), ("gongs", "公司"), ("kaish", "开始"),
    ("mingba", "明白"), ("xuex", "学习"), ("gongz", "工作"), ("kafe", "咖啡"),
    ("zhaj", "炸鸡"),
]

SUITE_ABBR_MIXED = [
    ("nh", "你好"), ("wsm", "为什么"), ("bzd", "不知道"), ("bhys", "不好意思"),
    ("dbq", "对不起"), ("nzm", "你怎么"), ("zmd", "这么多"), ("xxn", "谢谢你"),
    ("jt", "今天"), ("mt", "明天"), ("ws", "晚上"), ("hjbj", "好久不见"),
    ("sj", "时间"), ("dn", "电脑"), ("wx", "微信"), ("xsq", "显示器"),
    ("dq", "地区"), ("gl", "管理"), ("kf", "开发"), ("mingtiansw", "明天上午"),
    ("mingtianws", "明天晚上"), ("jintianws", "今天晚上"), ("buhaoys", "不好意思"),
    ("meiyouwt", "没有问题"), ("xiabanl", "下班了"), ("chifanlm", "吃饭了吗"),
    ("nizaigm", "你在干嘛"), ("wobuzd", "我不知道"), ("yiqicf", "一起吃饭"),
    ("wogangdj", "我刚到家"), ("woyijingdj", "我已经到家"), ("dengwoyx", "等我一下"),
    ("geiwofyx", "给我发一下"), ("meiyoubf", "没有办法"), ("kuaidianb", "快点吧"),
    ("zaijiam", "在家吗"), ("zhenhaoc", "真好吃"), ("gx", "关系"), ("hy", "会议"),
]

SUITE_LONG_AND_CTX = [
    ("nizaiganma", "你在干嘛", ""), ("wanshangchishenme", "晚上吃什么", ""),
    ("mingtianshangwuyaokaihui", "明天上午要开会", ""),
    ("zhegezhoumoyiqiqukandianying", "这个周末一起去看电影", ""),
    ("dengyixiawofani", "等一下我发你", ""), ("haodemashangdao", "好的马上到", ""),
    ("xiabanleyiqichifan", "下班了一起吃饭", ""), ("jintiantianqizhenhao", "今天天气真好", ""),
    ("shijianbuzaolewomenkuaidian", "时间不早了我们快点", ""),
    ("qingniquerenyixiawenjian", "请你确认一下文件", ""),
    ("womingtianyaochuchai", "我明天要出差", ""), ("quyinhangbanliyewu", "去银行办理业务", ""),
    ("zhegeyinyuehenhaoting", "这个音乐很好听", ""), ("tahenkuaijiuhuizhangda", "他很快就会长大", ""),
    ("zhetiaolutaichangle", "这条路太长了", ""), ("nizuijinzaimangma", "你最近在忙吗", ""),
    ("woyijingdaojiale", "我已经到家了", ""), ("mafannizaifayibian", "麻烦你再发一遍", ""),
    ("zhegewentizenmejiejue", "这个问题怎么解决", ""), ("mingtianzaoshangjidianchufa", "明天早上几点出发", ""),
    ("wobuzhidaozenmeban", "我不知道怎么办", ""), ("jintianwanshangchishenme", "今天晚上吃什么", ""),
    ("niyaobuyaoyiqiqu", "你要不要一起去", ""), ("woxianzaihenmang", "我现在很忙", ""),
    ("shaohougeinihuidianhua", "稍后给你回电话", ""),
    ("bushi", "布什", "乔治"), ("bushi", "不是", "真的"), ("shangwu", "上午", "明天"),
    ("xianmu", "羡慕", "我很"), ("yiyan", "一眼", "看了"), ("zijie", "字节", "一个"),
    ("zhiji", "知己", "难得"), ("yixia", "一下", "等"), ("yibian", "一遍", "再发"),
    ("daojia", "到家", "刚刚"), ("daojia", "到家", "已经"), ("chifan", "吃饭", "一起"),
    ("huoguo", "火锅", "吃"), ("naicha", "奶茶", "喝"), ("kafei", "咖啡", "喝"),
    ("buzao", "不早", "时间"), ("ganma", "干嘛", "在"), ("yisi", "意思", "不好"),
    ("waimai", "外卖", "点"), ("kuaidi", "快递", "拿"),
]

ALL_SUITES = [
    ("1. 2-char everyday", SUITE_2CHAR_COMMON, False),
    ("2. Fuzzy protection & recall", SUITE_FUZZY_PROTECT, True),
    ("3. 2+2 vs L2 hijack guard", SUITE_2PLUS2_VS_L2, False),
    ("4. Idioms & proper nouns", SUITE_IDIOMS_PROPER, False),
    ("5. Partial-pinyin prefix", SUITE_PARTIAL_PREFIX, False),
    ("6. Abbr & mixed-abbr", SUITE_ABBR_MIXED, False),
    ("7. Long phrases & prev-ctx", SUITE_LONG_AND_CTX, True),
]
