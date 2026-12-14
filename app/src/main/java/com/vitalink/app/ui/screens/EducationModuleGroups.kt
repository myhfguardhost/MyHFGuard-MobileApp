package com.vitalink.app.ui.screens

import com.vitalink.app.util.AppLanguage

internal data class EducationTopicGroup(val title: String, val videoKeys: List<String>)
internal data class EducationModuleGroup(val id: String, val title: String, val description: String, val topics: List<EducationTopicGroup>)

/**
 * One topic from the client's "Learning module and videos" list.
 * [id] is the same as the website (src/lib/educationVideos.ts), so a coin claimed on the
 * website counts on the app too. [file] is the video number in res/raw
 * (edu_en_NN.mp4 and edu_ms_NN.mp4); null means the client has not sent the video yet.
 */
internal data class EducationTopic(
    val id: String,
    val file: String?,
    val en: String,
    val ms: String,
    val zh: String,
    val ta: String
) {
    val title: String get() = AppLanguage.text(en, ms, zh, ta)
}

private data class EducationModule(
    val id: String,
    val title: List<String>,
    val description: List<String>,
    val topics: List<EducationTopic>
)

private val educationModules = listOf(
    EducationModule(
        "A",
        listOf("Start here", "Mulakan di sini", "从这里开始", "இங்கே தொடங்குங்கள்"),
        listOf(
            "Learn what heart failure is, which symptoms to watch and when to get help.",
            "Ketahui apa itu kegagalan jantung, simptom yang perlu diperhatikan dan bila perlu mendapatkan bantuan.",
            "了解什么是心力衰竭、需要留意的症状以及何时求助。",
            "இதய செயலிழப்பு என்றால் என்ன, கவனிக்க வேண்டிய அறிகுறிகள், எப்போது உதவி பெற வேண்டும் என்பதை அறியுங்கள்."
        ),
        listOf(
            EducationTopic("hf-what-is-heart-failure", "01", "What is heart failure?", "Apakah kegagalan jantung?", "什么是心力衰竭？", "இதய செயலிழப்பு என்றால் என்ன?"),
            EducationTopic("hf-symptoms-to-watch", "02", "Symptoms to watch", "Simptom yang perlu diperhatikan", "需要留意的症状", "கவனிக்க வேண்டிய அறிகுறிகள்"),
            EducationTopic("hf-when-to-call-or-go-to-hospital", "04", "When to call or go to hospital", "Bila perlu menghubungi atau pergi ke hospital", "何时打电话求助或去医院", "எப்போது அழைக்க வேண்டும் அல்லது மருத்துவமனைக்குச் செல்ல வேண்டும்"),
            EducationTopic("hf-check-ups-and-care-team", "05", "Check-ups and your care team", "Pemeriksaan susulan dan pasukan penjagaan anda", "复诊与您的医护团队", "பரிசோதனைகளும் உங்கள் பராமரிப்புக் குழுவும்"),
        )
    ),
    EducationModule(
        "B",
        listOf("Daily self-care", "Penjagaan kendiri harian", "日常自我护理", "தினசரி சுய பராமரிப்பு"),
        listOf(
            "Weight, salt, fluids, exercise and sleep.",
            "Berat badan, garam, cecair, senaman dan tidur.",
            "体重、盐分、液体、运动和睡眠。",
            "எடை, உப்பு, திரவங்கள், உடற்பயிற்சி மற்றும் தூக்கம்."
        ),
        listOf(
            EducationTopic("hf-daily-weight-and-numbers", "03", "Daily weight and your numbers", "Berat badan harian dan bacaan anda", "每日体重与您的数值", "தினசரி எடையும் உங்கள் அளவீடுகளும்"),
            EducationTopic("hf-eating-well-and-hidden-salt", "06", "Eating well and hidden salt", "Makan dengan sihat dan garam tersembunyi", "健康饮食与隐藏的盐分", "நல்ல உணவும் மறைந்திருக்கும் உப்பும்"),
            EducationTopic("hf-fluids-and-hot-weather", "07", "Fluids and hot weather", "Cecair dan cuaca panas", "液体摄入与炎热天气", "திரவங்களும் வெப்பமான வானிலையும்"),
            EducationTopic("hf-exercise-and-cardiac-rehab", "13", "Exercise and cardiac rehabilitation", "Senaman dan pemulihan jantung", "运动与心脏康复", "உடற்பயிற்சியும் இதய மறுவாழ்வும்"),
            EducationTopic("hf-sleep-and-breathing", null, "Sleep and breathing at night", "Tidur dan pernafasan pada waktu malam", "夜间睡眠与呼吸", "இரவில் தூக்கமும் சுவாசமும்"),
        )
    ),
    EducationModule(
        "C",
        listOf("My medicines", "Ubat-ubatan saya", "我的药物", "என் மருந்துகள்"),
        listOf(
            "How your heart failure medicines work and how to take them safely.",
            "Bagaimana ubat kegagalan jantung anda berfungsi dan cara mengambilnya dengan selamat.",
            "心力衰竭药物如何起作用，以及如何安全服用。",
            "உங்கள் இதய செயலிழப்பு மருந்துகள் எப்படி வேலை செய்கின்றன, அவற்றைப் பாதுகாப்பாக எப்படி எடுப்பது."
        ),
        listOf(
            EducationTopic("hf-your-medicines", "08", "Your medicines", "Ubat-ubatan anda", "您的药物", "உங்கள் மருந்துகள்"),
            EducationTopic("hf-water-pills", "09", "Water pills", "Pil air (diuretik)", "利尿剂（排水药）", "நீர் மாத்திரைகள் (டையூரிடிக்)"),
            EducationTopic("hf-ace-arb-arni", "10", "ACE inhibitor, ARB and ARNI", "Perencat ACE, ARB dan ARNI", "ACE抑制剂、ARB和ARNI", "ACE தடுப்பான், ARB மற்றும் ARNI"),
            EducationTopic("hf-beta-blockers-mras-sglt2", "11", "Beta-blockers, MRAs and SGLT2 inhibitors", "Penyekat beta, MRA dan perencat SGLT2", "β受体阻滞剂、MRA和SGLT2抑制剂", "பீட்டா பிளாக்கர்கள், MRA மற்றும் SGLT2 தடுப்பான்கள்"),
            EducationTopic("hf-safe-medicines", "12", "Safe medicines", "Ubat yang selamat", "安全用药", "பாதுகாப்பான மருந்துகள்"),
        )
    ),
    EducationModule(
        "D",
        listOf("Habits and other conditions", "Tabiat dan keadaan lain", "生活习惯与其他疾病", "பழக்கங்களும் பிற நோய்களும்"),
        listOf(
            "Smoking, alcohol, blood pressure, cholesterol, diabetes and kidneys.",
            "Merokok, alkohol, tekanan darah, kolesterol, diabetes dan buah pinggang.",
            "吸烟、饮酒、血压、胆固醇、糖尿病和肾脏。",
            "புகைபிடித்தல், மது, இரத்த அழுத்தம், கொழுப்பு, நீரிழிவு மற்றும் சிறுநீரகங்கள்."
        ),
        listOf(
            EducationTopic("hf-smoking-alcohol-drugs", "14", "Smoking, alcohol and drugs", "Merokok, alkohol dan dadah", "吸烟、饮酒与毒品", "புகைபிடித்தல், மது மற்றும் போதைப்பொருள்"),
            EducationTopic("hf-blood-pressure-and-cholesterol", "15", "Blood pressure and cholesterol", "Tekanan darah dan kolesterol", "血压与胆固醇", "இரத்த அழுத்தமும் கொழுப்பும்"),
            EducationTopic("hf-diabetes-and-kidneys", "16", "Diabetes and kidneys", "Diabetes dan buah pinggang", "糖尿病与肾脏", "நீரிழிவும் சிறுநீரகங்களும்"),
        )
    ),
    EducationModule(
        "E",
        listOf("Living well", "Hidup dengan baik", "健康生活", "நலமாக வாழ்தல்"),
        listOf(
            "Vaccines, travel, driving, mood and motivation.",
            "Vaksin, perjalanan, memandu, emosi dan motivasi.",
            "疫苗、旅行、驾驶、情绪与动力。",
            "தடுப்பூசிகள், பயணம், வாகனம் ஓட்டுதல், மனநிலை மற்றும் ஊக்கம்."
        ),
        listOf(
            EducationTopic("hf-vaccines-travel-driving", null, "Vaccines, travel and driving", "Vaksin, perjalanan dan memandu", "疫苗、旅行与驾驶", "தடுப்பூசிகள், பயணம் மற்றும் வாகனம் ஓட்டுதல்"),
            EducationTopic("hf-mood-and-motivation", null, "Mood, motivation and living well", "Emosi, motivasi dan hidup dengan baik", "情绪、动力与健康生活", "மனநிலை, ஊக்கம் மற்றும் நலமான வாழ்வு"),
        )
    ),
    EducationModule(
        "F",
        listOf("For family and caregivers", "Untuk keluarga dan penjaga", "给家人和照顾者", "குடும்பத்தினர் மற்றும் பராமரிப்பாளர்களுக்கு"),
        listOf(
            "How family members can help with daily care.",
            "Bagaimana ahli keluarga boleh membantu dalam penjagaan harian.",
            "家人如何协助日常护理。",
            "தினசரி பராமரிப்பில் குடும்பத்தினர் எப்படி உதவலாம்."
        ),
        listOf(
            EducationTopic("hf-family-and-caregivers", null, "For family and caregivers", "Untuk keluarga dan penjaga", "给家人和照顾者", "குடும்பத்தினர் மற்றும் பராமரிப்பாளர்களுக்கு"),
        )
    ),
    EducationModule(
        "G",
        listOf("Optional topics", "Topik pilihan", "可选主题", "விருப்பத் தலைப்புகள்"),
        listOf(
            "Implanted devices, intimacy, pregnancy and menopause.",
            "Peranti implan, keintiman, kehamilan dan menopaus.",
            "植入式装置、亲密关系、怀孕与更年期。",
            "பொருத்தப்பட்ட சாதனங்கள், நெருக்கம், கர்ப்பம் மற்றும் மாதவிடாய் நிறுத்தம்."
        ),
        listOf(
            EducationTopic("hf-implanted-devices", null, "Implanted devices", "Peranti implan", "植入式装置", "பொருத்தப்பட்ட சாதனங்கள்"),
            EducationTopic("hf-intimacy-pregnancy-menopause", null, "Intimacy, pregnancy and menopause", "Keintiman, kehamilan dan menopaus", "亲密关系、怀孕与更年期", "நெருக்கம், கர்ப்பம் மற்றும் மாதவிடாய் நிறுத்தம்"),
        )
    ),
)

/** Every topic that already has a video (these are the ones that can earn coins). */
internal fun educationTopicsWithVideo(): List<EducationTopic> =
    educationModules.flatMap { it.topics }.filter { it.file != null }

internal fun educationModuleGroups(): List<EducationModuleGroup> = educationModules.map { module ->
    EducationModuleGroup(
        module.id,
        AppLanguage.text(module.title[0], module.title[1], module.title[2], module.title[3]),
        AppLanguage.text(module.description[0], module.description[1], module.description[2], module.description[3]),
        module.topics.map { topic -> EducationTopicGroup(topic.title, listOfNotNull(topic.id.takeIf { topic.file != null })) }
    )
}
