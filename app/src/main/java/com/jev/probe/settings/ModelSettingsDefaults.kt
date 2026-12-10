package com.jev.probe.settings

object ModelSettingsDefaults {
    const val PROVIDER_OPENROUTER = "openrouter"
    const val PROVIDER_TYPESAFE = "typesafe"
    const val PROVIDER_CUSTOM = "custom"
    const val PROVIDER_OPENAI = "openai"

    const val JUDGE_BASE_OPENROUTER = "https://openrouter.ai/api"
    const val JUDGE_MODEL_OPENROUTER = "typesafe/jev-1.13"
    const val JUDGE_BASE_TYPESAFE = "https://api.typesafe.ai"
    const val JUDGE_MODEL_TYPESAFE = "jev-latest"

    const val REPLY_BASE = "https://openrouter.ai/api/v1"
    const val REPLY_MODEL = "deepseek/deepseek-chat-v3.1"
    const val DEEPSEEK_BASE = "https://api.deepseek.com/v1"
    const val DEEPSEEK_MODEL = "deepseek-chat"
    const val DASHSCOPE_BASE = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val DASHSCOPE_MODEL = "qwen-plus"

    const val VISION_BASE = "https://openrouter.ai/api/v1"
    const val VISION_MODEL = "qwen/qwen2.5-vl-72b-instruct"
}
