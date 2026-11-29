# 词库来源与许可

本项目（CrushWord）分发的词库数据来自以下开源项目，保留其原始许可声明：

## ECDICT

- 来源：https://github.com/skywind3000/ECDICT
- 许可：MIT License
- 许可全文：https://github.com/skywind3000/ECDICT/blob/master/LICENSE
- 用途：主词库，提供单词、音标、词性、中文释义、考试标签（gk/cet4/cet6/ielts/toefl/gre）、词频排名（frq/bnc）、变形词（exchange）

CrushWord 对 ECDICT 数据做了如下处理，未改变其语义：
- 按 `tag` 过滤生成分册词书（高考/CET4/CET6/IELTS/TOEFL/GRE）
- `translation` 字段中的字面量 `\n` 转换为真实换行并截断到 1-3 行
- 按 `frq`/`bnc` 排名升序赋值词书内索引 `i`
- 字段缩写映射（word→w, phonetic→ph, translation→d 等）

## 合规说明

- 以上数据来源均保留 LICENSE/NOTICE，App 内"设置 → 词库来源与许可"页面列出来源、许可与链接。
- 不使用从商业背单词 App 爬取、无 License 或明确禁止商用的词库作为分发底座。
- ECDICT 的 `detail`/`audio` 字段官方标注待完善，本项目不依赖其覆盖率。
