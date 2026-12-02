package com.example.conversationtitle.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TitleSanitizerTest {

    private static final int MAX = 24;

    // Single-line, quote-free cases: anything with newlines or double quotes
    // gets its own test, because @CsvSource would parse those as CSV syntax.
    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "排查 Spring AI 中转站 400 错误 | 排查 Spring AI 中转站 400 错误",
            "  排查中转站报错  | 排查中转站报错",
            "标题：修复超时问题 | 修复超时问题",
            "对话标题: Fix the relay | Fix the relay",
            "标题是：修复超时问题。 | 修复超时问题",
            "**《Spring AI 接入指南》** | Spring AI 接入指南",
            "`标题` | 标题",
            "1. 如何做 RAG 评估。 | 如何做 RAG 评估",
            "②（配置 CORS） | 配置 CORS",
            "## 标题 | 标题",
            "- 连接池耗尽排查 | 连接池耗尽排查",
            "“如何选择向量数据库？” | 如何选择向量数据库？",
            "「多轮对话记忆设计」 | 多轮对话记忆设计",
            "迁移到 Spring Boot 4.2…… | 迁移到 Spring Boot 4.2",
            "研究 ES6、TypeScript。 | 研究 ES6、TypeScript",
            "  Spring   AI   标题  | Spring AI 标题",
            "it's a title | it's a title",
            "C++ 服务迁移 | C++ 服务迁移",
            "--force 删除分支的风险 | --force 删除分支的风险",
            "🚀 灰度发布方案 | 🚀 灰度发布方案",
            "<think>用户想排查 400，标题应简短。</think>中转站 400 排查 | 中转站 400 排查",
    })
    void cleansModelOutput(String raw, String expected) {
        assertThat(TitleSanitizer.clean(raw, MAX)).isEqualTo(expected);
    }

    @Test
    void stripsDoubleQuotesAroundTheWholeTitle() {
        assertThat(TitleSanitizer.clean("\"Debugging the relay\"", MAX)).isEqualTo("Debugging the relay");
        assertThat(TitleSanitizer.clean("\"quoted\" title\"", MAX)).isEqualTo("\"quoted\" title\"");
    }

    @Test
    void collapsesTabsInsideTheTitle() {
        assertThat(TitleSanitizer.clean("Spring\tAI\t标题", MAX)).isEqualTo("Spring AI 标题");
    }

    @Test
    void keepsOnlyTheFirstLine() {
        assertThat(TitleSanitizer.clean("Spring AI 标题\n这是多余的解释，不应出现。", MAX)).isEqualTo("Spring AI 标题");
        assertThat(TitleSanitizer.clean("\n\n  排查 400  \n\n", MAX)).isEqualTo("排查 400");
    }

    @Test
    void usesTheLineAfterALeadIn() {
        assertThat(TitleSanitizer.clean("好的，标题如下：\n**MySQL 慢查询优化**", MAX)).isEqualTo("MySQL 慢查询优化");
        assertThat(TitleSanitizer.clean("Title:\nFix the relay", MAX)).isEqualTo("Fix the relay");
    }

    @Test
    void keepsABracketThatDoesNotWrapTheWholeTitle() {
        assertThat(TitleSanitizer.clean("(a) 和 (b) 的取舍", MAX)).isEqualTo("(a) 和 (b) 的取舍");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "   ", "\n\n", "<think>只有思考没有结尾标签" })
    void returnsEmptyWhenNothingUsable(String raw) {
        assertThat(TitleSanitizer.clean(raw, MAX)).isEmpty();
    }

    @Test
    void dropsEverythingAfterAnUnclosedThinkingTag() {
        assertThat(TitleSanitizer.clean("标题\n<think>后面是被截断的思考过程", MAX)).isEqualTo("标题");
    }

    @Test
    void truncatesByCodePointsNotChars() {
        // 4 rocket emoji are 8 UTF-16 chars but 4 code points.
        assertThat(TitleSanitizer.clean("🚀🚀🚀🚀 灰度发布方案", 4)).isEqualTo("🚀🚀🚀🚀");
        assertThat(TitleSanitizer.clean("a".repeat(50), 10)).hasSize(10);
    }

    @Test
    void truncationDoesNotSplitALatinWord() {
        // 20 characters cut through "store"; the cut backs up to the space before it.
        assertThat(TitleSanitizer.clean("Understanding vector store filtering options", 20))
                .isEqualTo("Understanding vector");
        // Exactly at a word end: nothing to back up from.
        assertThat(TitleSanitizer.clean("Optimizing React list re-renders on search", 32))
                .isEqualTo("Optimizing React list re-renders");
    }

    @Test
    void truncationDropsAnEnglishWordWhoseObjectWasCutOff() {
        assertThat(TitleSanitizer.clean("Kubernetes HPA scaling and custom metrics", 32))
                .isEqualTo("Kubernetes HPA scaling");
        assertThat(TitleSanitizer.clean("A guide to configuring connection pools", 24)).isEqualTo("A guide to configuring");
    }

    @Test
    void truncationDropsABracketWhoseContentWasCutOff() {
        assertThat(TitleSanitizer.clean("Docker container OOM kill (exit 137)", 32))
                .isEqualTo("Docker container OOM kill");
        // Balanced brackets stay.
        assertThat(TitleSanitizer.clean("(a) 和 (b) 的取舍问题在于优先级", 13)).isEqualTo("(a) 和 (b) 的取舍");
    }

    @Test
    void truncationOfChineseCutsBeforeAClauseJoiner() {
        assertThat(TitleSanitizer.clean("排查 Spring AI 中转站 400 与请求卡住问题", 24)).isEqualTo("排查 Spring AI 中转站 400");
        assertThat(TitleSanitizer.clean("订单状态在并发回调下会互相覆盖与退款流程不一致", 16))
                .isEqualTo("订单状态在并发回调下会互相覆盖");
    }

    @Test
    void truncationOfChineseDropsADanglingParticle() {
        assertThat(TitleSanitizer.clean("排查横向自动扩缩容的触发条件", 10)).isEqualTo("排查横向自动扩缩容");
    }

    @Test
    void truncationKeepsAJoinerThatIsPartOfAWord() {
        // "和" in "总和" sits in the first half, so it is not taken for a clause joiner.
        assertThat(TitleSanitizer.clean("总和统计口径与口径对齐问题", 6)).isEqualTo("总和统计口径");
    }

    @Test
    void detectsTheScriptOfATitle() {
        assertThat(TitleSanitizer.containsHan("排查 400")).isTrue();
        assertThat(TitleSanitizer.containsHan("Debugging the relay")).isFalse();
        assertThat(TitleSanitizer.containsHan("")).isFalse();
        assertThat(TitleSanitizer.containsHan(null)).isFalse();
    }

    @Test
    void truncationKeepsALatinWordWhenTheCutIsAtItsEnd() {
        assertThat(TitleSanitizer.clean("How to integrate Spring AI into an existing service", 24))
                .isEqualTo("How to integrate Spring");
    }

    @Test
    void truncationCutsChineseAnywhere() {
        assertThat(TitleSanitizer.clean("如何在 Spring AI 项目里接入标题子 agent 并做持久化", 19))
                .isEqualTo("如何在 Spring AI 项目里接入");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { "排查 400|true", "RAG|true", "……|false", "---|false", "·|false" })
    void detectsTitlesWithoutContent(String title, boolean meaningful) {
        assertThat(TitleSanitizer.isMeaningful(title)).isEqualTo(meaningful);
        assertThat(TitleSanitizer.isMeaningful("")).isFalse();
    }

    @Test
    void fallbackIsTheFirstLineOfTheFirstUserMessage() {
        List<Message> conversation = List.of(new UserMessage("  帮我看看这个报错\n\n堆栈在下面。  "),
            new AssistantMessage("好的"));

        assertThat(TitleSanitizer.fallback(conversation, MAX)).isEqualTo("帮我看看这个报错");
    }

    @Test
    void fallbackIsCutToLength() {
        assertThat(TitleSanitizer.fallback(List.of(new UserMessage("如何把一个单体的电商系统逐步拆分成微服务架构")), 10))
                .isEqualTo("如何把一个单体的电商");
    }

    @Test
    void fallbackDefaultsWhenNoUserMessageExists() {
        assertThat(TitleSanitizer.fallback(List.of(new AssistantMessage("你好")), MAX))
                .isEqualTo(TitleSanitizer.DEFAULT_TITLE);
        assertThat(TitleSanitizer.fallback(List.of(), MAX)).isEqualTo(TitleSanitizer.DEFAULT_TITLE);
        assertThat(TitleSanitizer.fallback(List.of(new UserMessage("   "), new UserMessage("。")), MAX))
                .isEqualTo(TitleSanitizer.DEFAULT_TITLE);
    }

}
