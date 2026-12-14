#!/usr/bin/env python3
"""
Corrects the Chinese captions (assets/education/edu_NN_zh.json) made by Azure Translator:
standard Chinese drug names, Malaysian food names, and a few mistranslations.
Safe to run more than once. Run it after "make_video_captions_azure.py translate",
then remake the Chinese voice:  make_video_captions_azure.py narrate --force NN --only zh
    python3 tools/fix_chinese_captions.py
"""
import json
import os

EDUCATION = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "education")

# Used in every video. Order matters: longer phrases first.
ALL = [
    ("水药丸", "利尿药"), ("水丸", "利尿药"), ("水药", "利尿药"),
]

FIXES = {
    "01": [("失去了一些电力", "失去了一些动力")],
    "02": [("松松紧身的衣服", "松开紧身的衣服"), ("归咎于风、高温", "归咎于风气、热气"), ("按压皮肤但留下凹痕", "按压皮肤后留下凹痕")],
    "03": [("使用同一个比例尺", "使用同一个体重秤"), ("同样的体型", "同样的体重秤"), ("输入号码和日期", "记下数字和日期"),
           ("多吃一颗利尿药", "多服一颗利尿药"), ("自行更换利尿药", "自行调整利尿药"), ("如果你不刻意减重", "如果你没有刻意减重体重却下降")],
    "04": [("诊所编号", "诊所电话号码"), ("黄色表示请立即致电", "黄色表示请今天致电"), ("绿色，继续前进", "绿色，照常进行"),
           ("黄牌，今天就打电话", "黄色，今天就打电话"), ("红，打999", "红色，打999")],
    "05": [("NT-Pro BNP", "NT-proBNP"), ("让每一次访问都变得有意义", "让每次复诊都有收获")],
    "06": [("牡蛎油", "蚝油"), ("布杜、天波亚克", "布度（budu）、榴莲酱（tempoyak）"), ("桑巴尔、伊坎比利斯", "参峇、江鱼仔"),
           ("阿查尔", "亚扎（acar）"), ("一大碗咖喱汤", "一大碗咖喱面"),
           ("别在你的纳西坎达尔上要求那么多夸。", "吃扁担饭（nasi kandar）时别要那么多咖喱汁（kuah）。"),
           ("我的雷布斯汤、米勋汤", "卤面（mee rebus）的汤、米粉汤"), ("参巴", "参峇"), ("奶酪和香肠。", "奶酪和峇拉煎（belacan）。"),
           ("他们的盐被隐藏了", "它们的盐是隐藏的"), ("班兰", "香兰"), ("Suku-suku Separuh 拼盘，加", "Suku-suku Separuh 餐盘："),
           ("许多药物含有钾", "许多代盐含有钾"), ("继续稳稳进食", "保持规律饮食"), ("它们都携带盐", "它们都含盐")],
    "07": [("限制输液量", "限制饮水量"), ("是否需要注射以及需要多少", "是否需要限制以及限多少"), ("咖啡、塔里克", "咖啡、拉茶（teh tarik）"),
           ("因为你的水肿", "因为你的利尿药"), ("口服药和其他一些药物", "和其他一些药物"), ("你可能会干燥", "你可能缺水了"),
           ("自己砍到更低", "自行减到更少"), ("就每天坚持在它内", "每天都要遵守"), ("不要越过它", "不要超过")],
    "08": [("保持后续访问", "按时复诊"), ("如果他们继续", "如果这些情况持续"), ("永远不要自己停下来", "永远不要自行停药")],
    "09": [("他们做什么？", "它有什么作用？"), ("防止液体进入的关键", "防止积液的关键"), ("多吃一些", "多服一些")],
    "10": [("依纳拉普利、佩林普利、洛沙坦、瓦尔萨坦和沙库比特利与瓦尔沙坦", "依那普利、培哚普利、氯沙坦、缬沙坦，以及沙库巴曲缬沙坦"),
           ("sacubitril valsartan", "沙库巴曲缬沙坦"), ("帮你换班", "帮你换药"), ("甲非那酸", "甲芬那酸"), ("ARBs", "ARB")],
    "11": [("恩格列丁或达格列芬", "恩格列净或达格列净"), ("MRAs", "MRA"), ("不要单独阻止他们任何一个", "不要自行停用其中任何一种"),
           ("起效时很安静", "是在默默起作用")],
    "12": [("先用止痛药", "先说止痛药"), ("甲非他他酸", "甲芬那酸"), ("汽水片", "泡腾片"), ("贾姆", "马来草药（jamu）"),
           ("避免在没有正确注册的情况下销售产品", "避免购买未经正式注册的产品"), ("NSAIDs", "非甾体抗炎药")],
    "13": [("慢慢增加剂量", "慢慢增加运动量"), ("有雾气的日子", "烟霾天"), ("请求转诊", "请医生转介你")],
    "14": [("马马克摊位", "嘛嘛档"), ("为什么想辞职", "为什么想戒烟"), ("如果你滑倒了", "如果你没忍住又抽了"),
           ("rokok daun 或 shisha", "rokok daun（叶子烟）或水烟（shisha）"), ("都会让心脏虚弱的身体承受压力", "都会加重虚弱心脏的负担")],
    "15": [("桑坦", "椰浆（santan）"), ("罗蒂卡奈", "印度煎饼（roti canai）"), ("头晕或头晕", "头晕或快要晕倒"), ("告诉你的队友", "告诉你的医疗团队")],
    "16": [("塔里克、科皮", "拉茶、咖啡（kopi）"), ("甜的痿", "甜糕（kuih）"), ("血糖摄入", "血糖"), ("Suku-suku Separuh盘子", "Suku-suku Separuh餐盘"),
           ("病假日", "生病期间")],
}


def main():
    changed = []
    for number in [f"{i:02d}" for i in range(1, 17)]:
        path = os.path.join(EDUCATION, f"edu_{number}_zh.json")
        captions = json.load(open(path, encoding="utf-8"))
        before = json.dumps(captions, ensure_ascii=False)
        for old, new in ALL + FIXES.get(number, []):
            for caption in captions:
                caption["text"] = caption["text"].replace(old, new)
        after = json.dumps(captions, ensure_ascii=False)
        if after != before:
            with open(path, "w", encoding="utf-8") as out:
                out.write(after)
            changed.append(number)
    print("changed:", " ".join(changed) or "none")


if __name__ == "__main__":
    main()
