package com.example.conversationtitle.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Validated
@ConfigurationProperties(prefix = "title-agent")
public class TitleAgentProperties {

    /** 标题子 agent 使用的模型；留空则沿用主模型（spring.ai.openai.chat.options.model）。 */
    private String model = "";

    @DecimalMin("0.0")
    @DecimalMax("2.0")
    private Double temperature = 0.2;

    /** 标题最大长度（Unicode 字符数）。既写进提示词，也是硬性截断上限。 */
    @Min(1)
    @Max(255)
    private int maxLength = 24;

    /** 参与归纳的最多消息条数；超出时保留开头 2 条和最近的若干条。 */
    @Min(1)
    private int maxMessages = 20;

    /** 单条消息最多保留的字符数，避免长回答撑大提示词。 */
    @Min(16)
    private int maxCharsPerMessage = 600;

    /** 每新增多少条消息重新归纳一次标题；0 表示只在首次生成。 */
    @Min(0)
    private int refreshInterval = 10;

    /**
     * 关闭推理模型的“思考”过程：在请求体里追加 {@code thinking.type: disabled}。
     * 归纳标题用不上推理，关掉后更快也更省 token。只对认这个参数的模型有意义
     * （GLM 系列）；不支持该参数的服务会直接拒绝请求，所以默认关闭，由配置打开。
     */
    private boolean disableThinking = false;

    /** 其他要原样追加到模型请求体里的服务商特有参数，例如 Qwen3 的 {@code enable_thinking: false}。 */
    private Map<String, Object> extraBody = new LinkedHashMap<>();

    /** 模型调用失败、写入兜底标题后，至少间隔多久才重试。 */
    @NotNull
    private Duration fallbackRetryAfter = Duration.ofMinutes(1);

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setTemperature(Double temperature) {
        this.temperature = temperature;
    }

    public int getMaxLength() {
        return maxLength;
    }

    public void setMaxLength(int maxLength) {
        this.maxLength = maxLength;
    }

    public int getMaxMessages() {
        return maxMessages;
    }

    public void setMaxMessages(int maxMessages) {
        this.maxMessages = maxMessages;
    }

    public int getMaxCharsPerMessage() {
        return maxCharsPerMessage;
    }

    public void setMaxCharsPerMessage(int maxCharsPerMessage) {
        this.maxCharsPerMessage = maxCharsPerMessage;
    }

    public int getRefreshInterval() {
        return refreshInterval;
    }

    public void setRefreshInterval(int refreshInterval) {
        this.refreshInterval = refreshInterval;
    }

    public boolean isDisableThinking() {
        return disableThinking;
    }

    public void setDisableThinking(boolean disableThinking) {
        this.disableThinking = disableThinking;
    }

    public Map<String, Object> getExtraBody() {
        return extraBody;
    }

    public void setExtraBody(Map<String, Object> extraBody) {
        this.extraBody = extraBody;
    }

    public Duration getFallbackRetryAfter() {
        return fallbackRetryAfter;
    }

    public void setFallbackRetryAfter(Duration fallbackRetryAfter) {
        this.fallbackRetryAfter = fallbackRetryAfter;
    }

}
