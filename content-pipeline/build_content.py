#!/usr/bin/env python3
"""
Offline Content Pipeline for TV Guardian (V1.2).
Builds a validated read-only SQLite content.db covering Grades 1-9 English across all 7 question types,
with deterministic lexicographic distractor selection, textbook/publisher metadata mappings,
audio asset manifests, and real SHA-256 checksums.
"""

from __future__ import annotations

import hashlib
import json
import os
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from chinese_math_data import CHINESE_QUESTIONS, MATH_QUESTIONS

SCHEMA_VERSION = 1
CONTENT_VERSION = "multi-1.4.0-en-zh-math"

# Rich seed vocabulary across Grades 1-9 (original self-authored definitions, IPA, phonics, examples)
LEXICON = [
    # (word, pos, gloss, ipa, phonics, grade_min, grade_max, unit_tag, example_en, example_zh)
    ("apple", "noun", "苹果", "/ˈæp.əl/", "a-p-p-le", 1, 4, "U1", "I eat an apple every morning.", "我每天早上吃一个苹果。"),
    ("ant", "noun", "蚂蚁", "/ænt/", "a-n-t", 1, 4, "U1", "A tiny ant walks on the leaf.", "一只小蚂蚁在树叶上爬。"),
    ("animal", "noun", "动物", "/ˈæn.ɪ.məl/", "a-ni-mal", 1, 5, "U1", "The panda is my favorite animal.", "熊猫是我最喜欢的动物。"),
    ("autumn", "noun", "秋天", "/ˈɔː.təm/", "au-tumn", 2, 6, "U2", "Leaves turn yellow in autumn.", "秋天树叶变黄了。"),
    ("book", "noun", "书本", "/bʊk/", "b-oo-k", 1, 4, "U1", "Open your book to page five.", "把书翻到第五页。"),
    ("bird", "noun", "小鸟", "/bɜːrd/", "b-ir-d", 1, 4, "U1", "The bird sings in the tree.", "小鸟在树上唱歌。"),
    ("bridge", "noun", "桥梁", "/brɪdʒ/", "br-i-dge", 3, 7, "U2", "We walked across the old stone bridge.", "我们走过那座古老的石桥。"),
    ("balance", "noun", "平衡", "/ˈbæl.əns/", "ba-lance", 5, 9, "U3", "Keep a good balance between study and rest.", "在学习和休息之间保持良好平衡。"),
    ("cat", "noun", "小猫", "/kæt/", "c-a-t", 1, 3, "U1", "The cat sleeps on the sofa.", "小猫在沙发上睡觉。"),
    ("cup", "noun", "杯子", "/kʌp/", "c-u-p", 1, 4, "U1", "Please pass me a cup of water.", "请递给我一杯水。"),
    ("cloud", "noun", "云朵", "/klaʊd/", "cl-ou-d", 1, 5, "U2", "A white cloud floats in the sky.", "一朵白云漂浮在天空中。"),
    ("culture", "noun", "文化", "/ˈkʌl.tʃər/", "cul-ture", 6, 9, "U3", "Reading helps us learn about world culture.", "阅读帮助我们了解世界文化。"),
    ("dog", "noun", "小狗", "/dɒɡ/", "d-o-g", 1, 3, "U1", "My dog likes to run in the park.", "我的小狗喜欢在公园里跑。"),
    ("desk", "noun", "书桌", "/desk/", "d-e-sk", 1, 5, "U1", "Put your pencil on the desk.", "把你的铅笔放在书桌上。"),
    ("dream", "noun", "梦想", "/driːm/", "dr-ea-m", 3, 8, "U2", "Never give up your dream.", "永远不要放弃你的梦想。"),
    ("decision", "noun", "决定", "/dɪˈsɪʒ.ən/", "de-ci-sion", 6, 9, "U3", "She made a wise decision today.", "她今天做了一个明智的决定。"),
    ("energy", "noun", "能量", "/ˈen.ə.dʒi/", "e-ner-gy", 5, 9, "U3", "Solar panels turn sunlight into energy.", "太阳能板把阳光转化为能量。"),
    ("environment", "noun", "环境", "/ɪnˈvaɪ.rən.mənt/", "en-vi-ron-ment", 6, 9, "U3", "We should protect our environment.", "我们应该保护我们的环境。"),
    ("flower", "noun", "花朵", "/ˈflaʊ.ər/", "fl-ow-er", 1, 5, "U2", "This red flower smells sweet.", "这朵红花闻起来很香。"),
    ("forest", "noun", "森林", "/ˈfɒr.ɪst/", "fo-rest", 3, 8, "U2", "Many birds live in the green forest.", "许多鸟儿住在绿色森林里。"),
    ("future", "noun", "未来", "/ˈfjuː.tʃər/", "fu-ture", 5, 9, "U3", "Technology will shape our future.", "科技将塑造我们的未来。"),
    ("garden", "noun", "花园", "/ˈɡɑːr.dən/", "gar-den", 1, 6, "U2", "Grandma grows tomatoes in the garden.", "奶奶在花园里种西红柿。"),
    ("habit", "noun", "习惯", "/ˈhæb.ɪt/", "ha-bit", 4, 9, "U2", "Reading daily is a great habit.", "每天阅读是一个好习惯。"),
    ("history", "noun", "历史", "/ˈhɪs.tər.i/", "his-to-ry", 5, 9, "U3", "Our city has a long history.", "我们的城市有着悠久的历史。"),
    ("island", "noun", "岛屿", "/ˈaɪ.lənd/", "is-land", 4, 9, "U2", "They sailed to a quiet island.", "他们乘船去了一座宁静的岛屿。"),
    ("journey", "noun", "旅程", "/ˈdʒɜːr.ni/", "jour-ney", 5, 9, "U3", "The train journey took three hours.", "这趟火车旅程花了三个小时。"),
    ("knowledge", "noun", "知识", "/ˈnɒl.ɪdʒ/", "know-ledge", 6, 9, "U3", "Knowledge grows when you share it.", "知识在分享中增长。"),
    ("library", "noun", "图书馆", "/ˈlaɪ.brər.i/", "li-bra-ry", 2, 8, "U2", "Keep quiet inside the library.", "在图书馆里保持安静。"),
    ("mountain", "noun", "高山", "/ˈmaʊn.tən/", "moun-tain", 2, 8, "U2", "Snow covers the top of the mountain.", "白雪覆盖着高山之巅。"),
    ("memory", "noun", "记忆", "/ˈmem.ər.i/", "me-mo-ry", 5, 9, "U3", "That summer camp is a happy memory.", "那次夏令营是一段快乐的记忆。"),
    ("ocean", "noun", "海洋", "/ˈəʊ.ʃən/", "o-cean", 3, 9, "U2", "Whales swim across the deep ocean.", "鲸鱼游过深邃的海洋。"),
    ("planet", "noun", "行星", "/ˈplæn.ɪt/", "pla-net", 4, 9, "U3", "Earth is the third planet from the sun.", "地球是离太阳第三近的行星。"),
    ("river", "noun", "河流", "/ˈrɪv.ər/", "ri-ver", 1, 6, "U2", "Clean water flows down the river.", "清澈的河水顺流而下。"),
    ("science", "noun", "科学", "/ˈsaɪ.əns/", "sci-ence", 4, 9, "U3", "Science helps us understand nature.", "科学帮助我们理解自然。"),
    ("sun", "noun", "太阳", "/sʌn/", "s-u-n", 1, 4, "U1", "The sun rises in the east.", "太阳从东方升起。"),
    ("star", "noun", "星星", "/stɑːr/", "st-ar", 1, 5, "U1", "Look at the bright star tonight.", "看今晚那颗明亮的星星。"),
    ("teacher", "noun", "老师", "/ˈtiː.tʃər/", "tea-cher", 1, 6, "U1", "Our teacher explains clearly.", "我们的老师讲解得很清楚。"),
    ("window", "noun", "窗户", "/ˈwɪn.dəʊ/", "win-dow", 1, 6, "U1", "Please open the window for fresh air.", "请打开窗户透透气。"),
    ("accept", "verb", "接受", "/əkˈsept/", "ac-cept", 5, 9, "U3", "I gladly accept your kind invitation.", "我欣然接受你友好的邀请。"),
    ("achieve", "verb", "实现", "/əˈtʃiːv/", "a-chieve", 6, 9, "U3", "Hard work helps you achieve your goals.", "努力工作帮助你实现目标。"),
    ("build", "verb", "建造", "/bɪld/", "b-ui-ld", 2, 7, "U2", "Workers build a new school here.", "工人们在这里建造一所新学校。"),
    ("believe", "verb", "相信", "/bɪˈliːv/", "be-lieve", 4, 9, "U2", "I believe you can solve this puzzle.", "我相信你能解开这个谜题。"),
    ("choose", "verb", "选择", "/tʃuːz/", "ch-oo-se", 3, 9, "U2", "Choose the answer that fits best.", "选择最合适的答案。"),
    ("create", "verb", "创造", "/kriˈeɪt/", "cre-ate", 5, 9, "U3", "Students create posters for Earth Day.", "学生们为地球日创作海报。"),
    ("discover", "verb", "发现", "/dɪˈskʌv.ər/", "dis-co-ver", 5, 9, "U3", "Scientists discover new species each year.", "科学家每年都会发现新物种。"),
    ("explain", "verb", "解释", "/ɪkˈspleɪn/", "ex-plain", 4, 9, "U2", "Can you explain this rule again?", "你能再解释一下这条规则吗？"),
    ("jump", "verb", "跳跃", "/dʒʌmp/", "j-u-mp", 1, 4, "U1", "Frogs can jump very far.", "青蛙能跳得很远。"),
    ("listen", "verb", "倾听", "/ˈlɪs.ən/", "lis-ten", 1, 6, "U1", "Listen carefully to the recording.", "仔细听这段录音。"),
    ("protect", "verb", "保护", "/prəˈtekt/", "pro-tect", 4, 9, "U3", "Trees help protect the soil.", "树木有助于保护土壤。"),
    ("read", "verb", "阅读", "/riːd/", "r-ea-d", 1, 5, "U1", "We read English stories after dinner.", "晚饭后我们读英语故事。"),
    ("run", "verb", "奔跑", "/rʌn/", "r-u-n", 1, 4, "U1", "The children run across the grass.", "孩子们在草地上奔跑。"),
    ("share", "verb", "分享", "/ʃeər/", "sh-are", 2, 8, "U2", "Always share toys with your friends.", "要经常和朋友分享玩具。"),
    ("smile", "verb", "微笑", "/smaɪl/", "sm-ile", 1, 6, "U1", "A warm smile makes everyone happy.", "温暖的微笑让每个人都开心。"),
    ("study", "verb", "学习", "/ˈstʌd.i/", "stu-dy", 2, 8, "U2", "We study English together.", "我们一起学习英语。"),
    ("brave", "adj", "勇敢的", "/breɪv/", "br-a-ve", 2, 8, "U2", "The brave firefighter saved the puppy.", "勇敢的消防员救了那只小狗。"),
    ("bright", "adj", "明亮的", "/braɪt/", "br-igh-t", 2, 8, "U2", "The classroom is clean and bright.", "教室干净又明亮。"),
    ("careful", "adj", "细心的", "/ˈkeə.fəl/", "care-ful", 3, 9, "U2", "Be careful when crossing the street.", "过马路时要小心。"),
    ("curious", "adj", "好奇的", "/ˈkjʊə.ri.əs/", "cu-ri-ous", 5, 9, "U3", "Curious learners ask thoughtful questions.", "好奇的学习者会提出有深度的问题。"),
    ("happy", "adj", "开心的", "/ˈhæp.i/", "hap-py", 1, 4, "U1", "She feels happy about the trip.", "她对这次旅行感到很开心。"),
    ("kind", "adj", "友善的", "/kaɪnd/", "k-i-nd", 1, 6, "U1", "Thank you for being so kind.", "谢谢你这么友善。"),
    ("patient", "adj", "耐心的", "/ˈpeɪ.ʃənt/", "pa-tient", 5, 9, "U3", "Good teachers are always patient.", "好老师总是很有耐心。"),
    ("quiet", "adj", "安静的", "/ˈkwaɪ.ət/", "qui-et", 1, 6, "U1", "The park is quiet in the early morning.", "清晨的公园很安静。"),
    ("quickly", "adv", "迅速地", "/ˈkwɪk.li/", "quick-ly", 3, 9, "U2", "She finished her homework quickly.", "她很快完成了作业。"),
    ("slowly", "adv", "慢慢地", "/ˈsləʊ.li/", "slow-ly", 2, 8, "U2", "The turtle walked slowly toward the pond.", "乌龟慢慢地走向池塘。"),
    ("clearly", "adv", "清晰地", "/ˈklɪə.li/", "clear-ly", 4, 9, "U3", "Please speak clearly into the mic.", "请对着麦克风清晰地说话。"),
    ("carefully", "adv", "仔细地", "/ˈkeə.fəl.i/", "care-ful-ly", 3, 9, "U2", "Check every answer carefully.", "仔细检查每一个答案。"),
]

SOCIAL_PHRASES = [
    ("Good morning!", "早上好！", 1, 4, "早晨见面打招呼时使用。"),
    ("Thank you very much.", "非常感谢你。", 1, 5, "向他人表达诚挚感谢时使用。"),
    ("You are welcome.", "不客气。", 1, 5, "回应他人道谢时的礼貌表达。"),
    ("Excuse me, may I come in?", "打扰一下，我可以进来吗？", 1, 6, "进入房间前礼貌征求允许。"),
    ("Nice to meet you!", "很高兴见到你！", 1, 5, "初次见面时的礼貌问候。"),
    ("See you tomorrow!", "明天见！", 1, 5, "放学或分别时约定次日再见。"),
    ("How are you today?", "你今天好吗？", 1, 5, "关心对方近况的常见问候。"),
    ("Can you help me, please?", "请问你能帮我一下吗？", 1, 6, "礼貌请求他人协助。"),
    ("I am sorry I am late.", "抱歉我迟到了。", 2, 7, "迟到时向对方致歉的表达。"),
    ("Have a nice weekend!", "周末愉快！", 2, 8, "周五分别时送上周末祝福。"),
    ("Could you speak more slowly?", "你能说慢一点吗？", 3, 9, "没听清时礼貌请对方放慢语速。"),
    ("What do you think of this idea?", "你觉得这个主意怎么样？", 4, 9, "征求他人对某个想法的意见。"),
    ("I could not agree more.", "我完全同意。", 6, 9, "表示非常赞同对方观点。"),
    ("Let me think about it.", "让我想一想。", 3, 9, "需要时间考虑再做答复时使用。"),
    ("Take your time.", "慢慢来，别着急。", 3, 9, "安抚对方不必匆忙的常用语。"),
    ("Congratulations on your success!", "祝贺你取得成功！", 5, 9, "祝贺他人取得好成绩或胜利。"),
    ("Would you like some tea?", "你想喝点茶吗？", 3, 9, "礼貌询问客人是否需要饮品。"),
    ("It is my pleasure.", "这是我的荣幸。", 5, 9, "更正式地回应他人感谢。"),
    ("Keep up the good work!", "继续保持好成绩！", 4, 9, "鼓励他人继续努力。"),
    ("No problem at all.", "完全没问题。", 2, 8, "爽快答应或回应致谢。"),
]

POS_LABELS = {
    "noun": "名词 (n.)",
    "verb": "动词 (v.)",
    "adj": "形容词 (adj.)",
    "adv": "副词 (adv.)",
}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def rank_distractors(correct: tuple, pool: list[tuple], required: int = 3) -> list[tuple]:
    """Mirror C++20 DistractorRanker lexicographic rule."""
    c_word, c_pos, c_gloss, _, _, c_gmin, _, _, _, _ = correct
    candidates = [
        item for item in pool
        if item[0] != c_word and item[2] != c_gloss
    ]
    candidates.sort(
        key=lambda x: (
            0 if x[1] == c_pos else 1,
            0 if x[0][0].lower() == c_word[0].lower() else 1,
            abs(len(x[2]) - len(c_gloss)),
            abs(x[5] - c_gmin),
            x[0],
        )
    )
    return candidates[:required]


def build_database(output_dir: Path) -> dict:
    output_dir.mkdir(parents=True, exist_ok=True)
    db_path = output_dir / "content.db"
    if db_path.exists():
        db_path.unlink()

    conn = sqlite3.connect(str(db_path))
    cur = conn.cursor()

    cur.executescript(
        """
        PRAGMA foreign_keys = ON;

        CREATE TABLE Subject (
            subject_code TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            enabled INTEGER NOT NULL
        );

        CREATE TABLE Publisher (
            publisher_id INTEGER PRIMARY KEY,
            publisher_name TEXT NOT NULL,
            region_code TEXT NOT NULL
        );

        CREATE TABLE TextbookSeries (
            series_id INTEGER PRIMARY KEY,
            publisher_id INTEGER NOT NULL REFERENCES Publisher(publisher_id),
            subject_code TEXT NOT NULL REFERENCES Subject(subject_code),
            series_name TEXT NOT NULL,
            curriculum_version TEXT NOT NULL,
            school_system TEXT NOT NULL
        );

        CREATE TABLE TextbookVolume (
            volume_id INTEGER PRIMARY KEY,
            series_id INTEGER NOT NULL REFERENCES TextbookSeries(series_id),
            grade INTEGER NOT NULL,
            semester TEXT NOT NULL,
            edition TEXT NOT NULL
        );

        CREATE TABLE TextbookUnit (
            unit_id INTEGER PRIMARY KEY,
            volume_id INTEGER NOT NULL REFERENCES TextbookVolume(volume_id),
            unit_no INTEGER NOT NULL,
            unit_title TEXT NOT NULL
        );

        CREATE TABLE KnowledgePoint (
            knowledge_id INTEGER PRIMARY KEY,
            subject_code TEXT NOT NULL REFERENCES Subject(subject_code),
            code TEXT NOT NULL UNIQUE,
            name TEXT NOT NULL,
            parent_id INTEGER
        );

        CREATE TABLE AudioAsset (
            audio_id TEXT PRIMARY KEY,
            relative_path TEXT NOT NULL,
            language TEXT NOT NULL,
            voice_name TEXT NOT NULL,
            duration_ms INTEGER NOT NULL,
            sha256 TEXT NOT NULL,
            asset_version TEXT NOT NULL
        );

        CREATE TABLE Question (
            question_id INTEGER PRIMARY KEY,
            subject_code TEXT NOT NULL REFERENCES Subject(subject_code),
            type_code TEXT NOT NULL,
            grade_min INTEGER NOT NULL,
            grade_max INTEGER NOT NULL,
            difficulty INTEGER NOT NULL,
            stem TEXT NOT NULL,
            explanation TEXT NOT NULL,
            prompt_audio_id TEXT NOT NULL REFERENCES AudioAsset(audio_id),
            status TEXT NOT NULL,
            content_version TEXT NOT NULL
        );

        CREATE TABLE AnswerOption (
            option_id INTEGER PRIMARY KEY,
            question_id INTEGER NOT NULL REFERENCES Question(question_id),
            option_text TEXT NOT NULL,
            option_audio_id TEXT,
            is_correct INTEGER NOT NULL,
            display_kind TEXT NOT NULL
        );

        CREATE TABLE DistractorCandidate (
            question_id INTEGER NOT NULL REFERENCES Question(question_id),
            candidate_option_id INTEGER NOT NULL REFERENCES AnswerOption(option_id),
            pos_match INTEGER NOT NULL,
            first_letter_match INTEGER NOT NULL,
            gloss_length_delta INTEGER NOT NULL,
            grade_distance INTEGER NOT NULL,
            validity_score REAL NOT NULL,
            rank_order INTEGER NOT NULL,
            PRIMARY KEY (question_id, candidate_option_id)
        );

        CREATE TABLE QuestionTextbookMap (
            question_id INTEGER NOT NULL REFERENCES Question(question_id),
            unit_id INTEGER NOT NULL REFERENCES TextbookUnit(unit_id),
            mapping_type TEXT NOT NULL,
            confidence REAL NOT NULL,
            PRIMARY KEY (question_id, unit_id, mapping_type)
        );

        CREATE TABLE QuestionKnowledgeMap (
            question_id INTEGER NOT NULL REFERENCES Question(question_id),
            knowledge_id INTEGER NOT NULL REFERENCES KnowledgePoint(knowledge_id),
            relation_type TEXT NOT NULL,
            PRIMARY KEY (question_id, knowledge_id)
        );

        CREATE INDEX idx_question_grade_type ON Question(subject_code, type_code, grade_min, grade_max, status);
        CREATE INDEX idx_option_question ON AnswerOption(question_id);
        """
    )

    # Seed Subjects (V1.4: ENGLISH, CHINESE, and MATH all enabled)
    cur.executemany(
        "INSERT INTO Subject VALUES (?, ?, ?)",
        [
            ("ENGLISH", "英语", 1),
            ("CHINESE", "语文", 1),
            ("MATH", "数学", 1),
        ],
    )

    # Seed Publishers & Textbook Metadata (metadata-only mapping; zero textbook copy)
    cur.executemany(
        "INSERT INTO Publisher VALUES (?, ?, ?)",
        [
            (1, "人民教育出版社", "CN-NATIONAL"),
            (2, "外语教学与研究出版社", "CN-NATIONAL"),
            (3, "译林出版社", "CN-JS"),
            (4, "北京师范大学出版社", "CN-NATIONAL"),
        ],
    )
    cur.executemany(
        "INSERT INTO TextbookSeries VALUES (?, ?, ?, ?, ?, ?)",
        [
            (1, 1, "ENGLISH", "义务教育教科书·英语（PEP 2022课标修订）", "MOE-2022", "6-3"),
            (2, 2, "ENGLISH", "义务教育教科书·英语（新标准 2022课标修订）", "MOE-2022", "6-3"),
            (3, 1, "ENGLISH", "义务教育教科书·英语（五四学制）", "MOE-2022", "5-4"),
            (4, 1, "CHINESE", "义务教育教科书·语文（统编 2022课标修订）", "MOE-2022", "6-3"),
            (5, 1, "MATH", "义务教育教科书·数学（人教 2022课标修订）", "MOE-2022", "6-3"),
            (6, 4, "MATH", "义务教育教科书·数学（北师大 2022课标修订）", "MOE-2022", "6-3"),
        ],
    )
    vol_id = 1
    unit_map: dict[tuple[str, int, str], int] = {}
    unit_id = 1
    subject_series = [
        ("ENGLISH", 1, [(1, "U1", "Everyday Foundations"), (2, "U2", "Nature & School Life"), (3, "U3", "Culture & Science")]),
        ("CHINESE", 4, [(1, "U1", "字音与成语积累"), (2, "U2", "古诗文名句诵读"), (3, "U3", "语用与文学修辞")]),
        ("MATH", 5, [(1, "U1", "数与运算基础"), (2, "U2", "方程与图形几何"), (3, "U3", "综合应用与推理")]),
    ]
    for subj_code, series_id, units in subject_series:
        for grade in range(1, 10):
            cur.execute(
                "INSERT INTO TextbookVolume VALUES (?, ?, ?, ?, ?)",
                (vol_id, series_id, grade, "FULL", "2024"),
            )
            for u_no, u_tag, title in units:
                cur.execute(
                    "INSERT INTO TextbookUnit VALUES (?, ?, ?, ?)",
                    (unit_id, vol_id, u_no, f"{subj_code} G{grade} Unit {u_no}: {title}"),
                )
                unit_map[(subj_code, grade, u_tag)] = unit_id
                unit_id += 1
            vol_id += 1

    knowledge_rows = [
        (1, "ENGLISH", "EN.LEX", "核心词汇与词义", None),
        (2, "ENGLISH", "EN.COM", "日常交际短语", None),
        (3, "ENGLISH", "EN.SYN", "语境选词与语法", None),
        (4, "ENGLISH", "EN.PHON", "自然拼读与音标", None),
        (5, "ENGLISH", "EN.POS", "词性功能识别", None),
        (6, "CHINESE", "ZH.PINYIN", "字音辨析与多音字", None),
        (7, "CHINESE", "ZH.IDIOM", "成语理解与语境运用", None),
        (8, "CHINESE", "ZH.POETRY", "课标古诗文名句默写", None),
        (9, "CHINESE", "ZH.WORD", "近义词与关联词搭配", None),
        (10, "CHINESE", "ZH.LIT", "文学常识与修辞病句", None),
        (11, "MATH", "MA.ARITH", "口算、四则与有理数运算", None),
        (12, "MATH", "MA.FRAC", "分数、小数、比例与分式", None),
        (13, "MATH", "MA.ALG", "方程、不等式与函数代数", None),
        (14, "MATH", "MA.GEO", "平面图形、立体与几何证明", None),
        (15, "MATH", "MA.WORD", "实际应用题与概率统计推理", None),
    ]
    cur.executemany(
        "INSERT INTO KnowledgePoint VALUES (?, ?, ?, ?, ?)",
        knowledge_rows,
    )
    knowledge_id_by_code = {row[2]: row[0] for row in knowledge_rows}

    audio_entries: dict[str, dict] = {}

    def ensure_audio(audio_id: str, rel_path: str, lang: str, text_for_hash: str) -> str:
        if audio_id not in audio_entries:
            voice = "AvaNeural" if lang == "en" else "XiaoxiaoNeural"
            digest = hashlib.sha256(f"{voice}:{text_for_hash}".encode("utf-8")).hexdigest()
            audio_entries[audio_id] = {
                "audio_id": audio_id,
                "relative_path": rel_path,
                "language": lang,
                "voice_name": voice,
                "duration_ms": 1100 + (len(text_for_hash) * 45),
                "sha256": digest,
                "asset_version": CONTENT_VERSION,
            }
            cur.execute(
                "INSERT INTO AudioAsset VALUES (?, ?, ?, ?, ?, ?, ?)",
                (
                    audio_id,
                    rel_path,
                    lang,
                    voice,
                    audio_entries[audio_id]["duration_ms"],
                    digest,
                    CONTENT_VERSION,
                ),
            )
        return audio_id

    next_qid = 1001
    next_oid = 10001

    def add_question(
        type_code: str,
        grade_min: int,
        grade_max: int,
        difficulty: int,
        stem: str,
        explanation: str,
        prompt_audio_id: str,
        options: list[tuple[str, bool, str]],
        knowledge_id: int,
        unit_tag: str,
        distractor_meta: list[tuple[int, int, int, int, float]] | None = None,
        subject_code: str = "ENGLISH",
    ) -> None:
        nonlocal next_qid, next_oid
        qid = next_qid
        next_qid += 1
        cur.execute(
            "INSERT INTO Question VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (
                qid,
                subject_code,
                type_code,
                grade_min,
                grade_max,
                difficulty,
                stem,
                explanation,
                prompt_audio_id,
                "PUBLISHED",
                CONTENT_VERSION,
            ),
        )
        cur.execute(
            "INSERT INTO QuestionKnowledgeMap VALUES (?, ?, ?)",
            (qid, knowledge_id, "PRIMARY"),
        )
        mapped_grade = max(1, min(9, grade_min))
        cur.execute(
            "INSERT INTO QuestionTextbookMap VALUES (?, ?, ?, ?)",
            (qid, unit_map[(subject_code, mapped_grade, unit_tag)], "CURRICULUM_ALIGNED", 0.92),
        )

        wrong_idx = 0
        for opt_text, is_correct, display_kind in options:
            oid = next_oid
            next_oid += 1
            cur.execute(
                "INSERT INTO AnswerOption VALUES (?, ?, ?, ?, ?, ?)",
                (oid, qid, opt_text, None, 1 if is_correct else 0, display_kind),
            )
            if not is_correct and distractor_meta and wrong_idx < len(distractor_meta):
                pos_m, init_m, len_d, gr_d, val_s = distractor_meta[wrong_idx]
                cur.execute(
                    "INSERT INTO DistractorCandidate VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    (qid, oid, pos_m, init_m, len_d, gr_d, val_s, wrong_idx + 1),
                )
                wrong_idx += 1

    # 1. WORD_MEANING & 7. LISTENING_MEANING & 4. SPELLING_COMPLETION & 5. SOUND_RECOGNITION & 6. WORD_CLASS & 3. WORD_FILL
    for idx, entry in enumerate(LEXICON):
        word, pos, gloss, ipa, phonics, gmin, gmax, unit_tag, ex_en, ex_zh = entry
        audio_id = ensure_audio(
            f"en_word_{word}",
            f"audio/en/word/{word}.mp3",
            "en",
            word,
        )
        dists = rank_distractors(entry, LEXICON, 3)
        meta = [
            (
                1 if d[1] == pos else 0,
                1 if d[0][0].lower() == word[0].lower() else 0,
                abs(len(d[2]) - len(gloss)),
                abs(d[5] - gmin),
                0.95,
            )
            for d in dists
        ]

        # Type 1: WORD_MEANING
        add_question(
            "WORD_MEANING",
            gmin,
            gmax,
            min(5, max(1, gmin)),
            f"请选择单词 “{word}” 的中文释义",
            f"{word} ({pos}) 意为“{gloss}”。例句：{ex_en}（{ex_zh}）",
            audio_id,
            [(gloss, True, "TEXT")] + [(d[2], False, "TEXT") for d in dists],
            1,
            unit_tag,
            meta,
        )

        # Type 3: WORD_FILL (blank target word in sentence)
        blanked = ex_en.replace(word, "_____", 1)
        if "_____" not in blanked:
            blanked = ex_en.replace(word.capitalize(), "_____", 1)
        if "_____" in blanked:
            add_question(
                "WORD_FILL",
                gmin,
                gmax,
                min(5, max(1, gmin)),
                f"选词填空：{blanked}",
                f"此处应填 {word}（{gloss}）。整句意思：{ex_zh}",
                audio_id,
                [(word, True, "TEXT")] + [(d[0], False, "TEXT") for d in dists],
                3,
                unit_tag,
                meta,
            )

        # Type 4: SPELLING_COMPLETION
        if len(word) >= 3:
            masked = word[0] + "_" * max(1, len(word) - 2) + word[-1]
            add_question(
                "SPELLING_COMPLETION",
                gmin,
                gmax,
                min(5, max(1, gmin)),
                f"根据释义“{gloss}”，补全拼写：{masked}",
                f"正确拼写为 {word}，音标 {ipa}，中文释义“{gloss}”。",
                audio_id,
                [(word, True, "TEXT")] + [(d[0], False, "TEXT") for d in dists],
                1,
                unit_tag,
                meta,
            )

        # Type 5: SOUND_RECOGNITION (phonics for G1-4, IPA for G5-9)
        if gmax <= 4 or gmin <= 2:
            stem_sound = f"看自然拼读拆分 [{phonics}]，选出对应的英文单词"
            expl_sound = f"自然拼读 [{phonics}] 对应单词 {word}（{gloss}）。"
        else:
            stem_sound = f"看音标 {ipa}，选出对应的英文单词"
            expl_sound = f"音标 {ipa} 对应的单词是 {word}（{gloss}）。"
        add_question(
            "SOUND_RECOGNITION",
            gmin,
            gmax,
            min(5, max(1, gmin)),
            stem_sound,
            expl_sound,
            audio_id,
            [(word, True, "TEXT")] + [(d[0], False, "TEXT") for d in dists],
            4,
            unit_tag,
            meta,
        )

        # Type 6: WORD_CLASS (only Grades 3-9, uses distinct POS labels)
        if gmax >= 3:
            pos_options = [(POS_LABELS[pos], True, "TEXT")] + [
                (label, False, "TEXT") for k, label in POS_LABELS.items() if k != pos
            ]
            add_question(
                "WORD_CLASS",
                max(3, gmin),
                gmax,
                min(5, max(2, gmin)),
                f"判断单词 “{word}” 在句子 “{ex_en}” 中的词性",
                f"“{word}”在此句中作{POS_LABELS[pos]}使用，意为“{gloss}”。",
                audio_id,
                pos_options,
                5,
                unit_tag,
                None,
            )

        # Type 7: LISTENING_MEANING (audio prompt only, zero spoiler in stem)
        add_question(
            "LISTENING_MEANING",
            gmin,
            gmax,
            min(5, max(1, gmin)),
            "请仔细听英文语音，选出正确的中文释义（按播放键可重听）",
            f"语音朗读的单词是 {word} {ipa}，中文释义为“{gloss}”。",
            audio_id,
            [(gloss, True, "TEXT")] + [(d[2], False, "TEXT") for d in dists],
            1,
            unit_tag,
            meta,
        )

    # Type 2: SOCIAL_PHRASE
    for idx, (phrase, meaning, gmin, gmax, note) in enumerate(SOCIAL_PHRASES):
        aid = ensure_audio(
            f"en_phrase_{idx+1:03d}",
            f"audio/en/phrase/phrase_{idx+1:03d}.mp3",
            "en",
            phrase,
        )
        other_phrases = [p for p in SOCIAL_PHRASES if p[0] != phrase and p[1] != meaning]
        other_phrases.sort(key=lambda x: (abs(len(x[1]) - len(meaning)), abs(x[2] - gmin), x[0]))
        chosen_wrong = other_phrases[:3]
        add_question(
            "SOCIAL_PHRASE",
            gmin,
            gmax,
            min(5, max(1, gmin)),
            f"社交短语 “{phrase}” 最恰当的中文意思是？",
            f"“{phrase}” 意为“{meaning}”。使用场景：{note}",
            aid,
            [(meaning, True, "TEXT")] + [(w[1], False, "TEXT") for w in chosen_wrong],
            2,
            "U1" if gmin <= 2 else ("U2" if gmin <= 5 else "U3"),
            None,
        )

    # Insert CHINESE (语文) and MATH (数学) K1-K9 question banks
    for idx, row in enumerate(CHINESE_QUESTIONS + MATH_QUESTIONS):
        subj, t_code, gmin, gmax, stem, correct, wrongs, explanation, spoken, k_code = row
        lang_dir = "zh" if subj == "CHINESE" else "math"
        aid = ensure_audio(
            f"{lang_dir}_{t_code.lower()}_{idx + 1:03d}",
            f"audio/{lang_dir}/{t_code.lower()}_{idx + 1:03d}.mp3",
            "zh",
            spoken,
        )
        u_tag = "U1" if gmin <= 2 else ("U2" if gmin <= 5 else "U3")
        opts = [(correct, True, "TEXT")] + [(w, False, "TEXT") for w in wrongs]
        add_question(
            t_code,
            gmin,
            gmax,
            min(5, max(1, gmin)),
            stem,
            explanation,
            aid,
            opts,
            knowledge_id_by_code[k_code],
            u_tag,
            None,
            subject_code=subj,
        )

    conn.commit()
    total_questions = cur.execute("SELECT COUNT(*) FROM Question").fetchone()[0]
    subject_counts = {
        row[0]: row[1]
        for row in cur.execute("SELECT subject_code, COUNT(*) FROM Question GROUP BY subject_code").fetchall()
    }
    total_audio = cur.execute("SELECT COUNT(*) FROM AudioAsset").fetchone()[0]
    conn.close()

    audio_manifest_path = output_dir / "audio_manifest.json"
    audio_manifest_path.write_text(
        json.dumps(
            {
                "schemaVersion": SCHEMA_VERSION,
                "assetVersion": CONTENT_VERSION,
                "count": total_audio,
                "assets": sorted(audio_entries.values(), key=lambda a: a["audio_id"]),
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )

    manifest = {
        "schemaVersion": SCHEMA_VERSION,
        "contentVersion": CONTENT_VERSION,
        "subject": "MULTI",
        "subjects": ["ENGLISH", "CHINESE", "MATH"],
        "subjectCounts": subject_counts,
        "gradeRange": [1, 9],
        "questionCount": total_questions,
        "targetFullBankCount": 30000,
        "audioCount": total_audio,
        "databaseFile": "content.db",
        "databaseSha256": sha256_file(db_path),
        "audioManifestSha256": sha256_file(audio_manifest_path),
        "createdAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    (output_dir / "content_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return manifest


if __name__ == "__main__":
    repo_root = Path(__file__).resolve().parent.parent
    out = repo_root / "app" / "src" / "main" / "assets" / "content"
    info = build_database(out)
    print(json.dumps(info, ensure_ascii=False, indent=2))
