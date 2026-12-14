package org.shengjing.phone;

/** Match a provider to a credential before asking for consent. Never trust a label from the relay. */
enum PlanProvider {
    MOCK("mock", "mock", "sj_m_", "模拟演练"),
    CAMPUS("whu", "whu", "sj_w_", "校内模型服务"),
    DEEPSEEK("deepseek", "live", "sj_l_", "DeepSeek");

    final String source, mode, label;
    private final String prefix;

    PlanProvider(String source, String mode, String prefix, String label) {
        this.source=source;
        this.mode=mode;
        this.prefix=prefix;
        this.label=label;
    }

    static PlanProvider paired(String mode) {
        for (PlanProvider p:values()) if (p.mode.equals(mode)) return p;
        return null;
    }

    static PlanProvider invited(String code) {
        if (code==null) return null;
        for (PlanProvider p:values()) {
            if (code.startsWith(p.prefix) && code.substring(p.prefix.length()).matches("[A-Za-z0-9_-]{32}"))
                return p;
        }
        return null;
    }

    static PlanProvider reported(String source) {
        for (PlanProvider p:values()) if (p.source.equals(source)) return p;
        return null;
    }
}
