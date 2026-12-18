package vyme.ai.agent.feature.settings.presentation.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import compose.icons.FeatherIcons
import compose.icons.feathericons.Cloud
import compose.icons.feathericons.Cpu
import android.content.Context
import androidx.compose.ui.res.stringResource

/**
 * The brand key finally hit by the provider: First, identify the brand name by the provider name. If it is not hit, then identify the brand key by the agreement type.
 * The matching priority is the same as [modelBrandKey]; returning null means no logo can be displayed.
 */
fun providerBrandKey(provider: AIProviderConfig?): String? {
    if (provider == null) return null
    val nameKey = modelBrandKey(provider.name)
    if (brandLogoRes(nameKey) != null) return nameKey
    return when (provider.type) {
        vyme.ai.agent.feature.settings.domain.model.ProviderType.OPENAI -> "openai"
        vyme.ai.agent.feature.settings.domain.model.ProviderType.ANTHROPIC -> "anthropic"
        vyme.ai.agent.feature.settings.domain.model.ProviderType.GEMINI -> "google"
    }
}

/**
 * Matches the corresponding brand logo drawable resources according to the provider's brand key (name recognition is given priority, protocol type is covered).
 */
fun providerLogoRes(provider: AIProviderConfig?): Int? =
    providerBrandKey(provider)?.let { brandLogoRes(it) }

/**
 * Infer the brand classification key (lowercase English logo) based on the model name.
 * Consistent with providerLogoRes / modelLogoRes matching priority, ensuring that "zhipu" will not hit "glm" first, etc.
 * The returned brand key can be used for grouping and logo search.
 */
fun modelBrandKey(modelName: String): String {
    val target = modelName.lowercase()
    return when {
        target.contains("doubao") || target.contains("Bean bag") -> "doubao"
        // minimax must be ranked before grok: names such as minimaxai contain "xai", otherwise they will be mismatched by grok rules.
        target.contains("minimax") || target.contains("abab") -> "minimax"
        target.contains("moonshot") || target.contains("kimi") -> "moonshot"
        target.contains("zhipu") || target.contains("Wisdom spectrum") || target.contains("bigmodel") || target.contains("glm") -> "zhipu"
        // alibaba / Tongyi Qianwen: qwen belongs to the alibaba brand (Alibaba Cloud Tongyi), and its priority is before gemini to prevent mismatching.
        target.contains("qwen") || target.contains("General meaning") || target.contains("alibaba") || target.contains("aliyun") || target.contains("dashscope") -> "alibaba"
        target.contains("deepseek") || target.contains("deep-seek") -> "deepseek"
        target.contains("grok") || target.contains("xai") -> "grok"
        target.contains("groq") -> "groq"
        target.contains("claude") || target.contains("anthropic") -> "anthropic"
        // google/gemini: gemma and gemini are both under the google brand.
        target.contains("google") || target.contains("gemini") || target.contains("gemma") -> "google"
        target.contains("hunyuan") || target.contains("Hunyuan") || target.contains("tencent") || target.contains("hy") -> "hunyuan"
        target.contains("openrouter") -> "openrouter"
        target.contains("perplexity") -> "perplexity"
        target.contains("siliconflow") || target.contains("Silicon based") -> "siliconflow"
        // ollama must precede meta: the ollama name contains "llama", otherwise it will be mismatched by meta rules.
        target.contains("ollama") -> "ollama"
        target.contains("meta") || target.contains("llama") -> "meta"
        target.contains("mistral") -> "mistral"
        target.contains("gpt") || target.contains("o1") || target.contains("o3") || target.contains("o4") || target.contains("openai") || target.contains("chatgpt") || target.contains("dall-e") -> "openai"
        else -> "other"
    }
}

/** Brand key → User visible display name */
fun brandDisplayName(context: Context, key: String): String = when (key) {
    "doubao" -> context.getString(R.string.provider_brand_doubao)
    "minimax" -> "MiniMax"
    "moonshot" -> "Moonshot"
    "zhipu" -> context.getString(R.string.provider_brand_zhipu)
    "alibaba" -> "Alibaba"
    "deepseek" -> "DeepSeek"
    "grok" -> "Grok"
    "groq" -> "Groq"
    "anthropic" -> "Anthropic"
    "google" -> "Google"
    "hunyuan" -> context.getString(R.string.provider_brand_hunyuan)
    "openrouter" -> "OpenRouter"
    "perplexity" -> "Perplexity"
    "siliconflow" -> context.getString(R.string.provider_brand_siliconflow)
    "ollama" -> "Ollama"
    "meta" -> "Meta"
    "mistral" -> "Mistral"
    "openai" -> "OpenAI"
    "other" -> context.getString(R.string.common_other)
    else -> key.replaceFirstChar { it.uppercase() }
}

/** Brand key → corresponds to the logo drawable resource, and returns null if there is no match. */
fun brandLogoRes(key: String): Int? = when (key) {
    "doubao" -> R.drawable.logo_doubao
    "minimax" -> R.drawable.logo_minimax
    "moonshot" -> R.drawable.logo_moonshot
    "zhipu" -> R.drawable.logo_zhipu
    "alibaba" -> R.drawable.logo_qwen
    "deepseek" -> R.drawable.logo_deepseek
    "grok" -> R.drawable.logo_grok
    "groq" -> R.drawable.logo_groq
    "anthropic" -> R.drawable.logo_anthropic
    "google" -> R.drawable.logo_gemini
    "hunyuan" -> R.drawable.logo_hunyuan
    "openrouter" -> R.drawable.logo_openrouter
    "perplexity" -> R.drawable.logo_perplexity
    "siliconflow" -> R.drawable.logo_siliconflow
    "ollama" -> R.drawable.logo_ollama
    "meta" -> R.drawable.logo_meta
    "mistral" -> R.drawable.logo_mistral
    "openai" -> R.drawable.logo_openai
    else -> null
}

/** Whether to apply a theme color tint to the logo; brands that retain their original colors (such as hunyuan/siliconflow multi-color logos) are not included in this list. */
private fun shouldTintModelLogo(key: String): Boolean =
    key == "grok" || key == "groq" || key == "moonshot" || key == "openai" ||
        key == "openrouter" || key == "perplexity" ||
        key == "ollama" || key == "meta" || key == "mistral"

@Composable
private fun modelLogoTint(): Color {
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return if (isDarkTheme) Color.White else Color.Black
}

/**
 * Render the brand logo icon; if there is no match or provider is null, the default Cpu icon will be displayed.
 */
@Composable
fun ProviderLogoIcon(
    provider: AIProviderConfig?,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    val res = providerLogoRes(provider)
    if (res != null) {
        val brandKey = providerBrandKey(provider)
        Image(
            painter = painterResource(res),
            contentDescription = provider?.name ?: "AI Vendor",
            colorFilter = if (brandKey != null && shouldTintModelLogo(brandKey)) ColorFilter.tint(modelLogoTint()) else null,
            modifier = modifier.size(size)
        )
    } else {
        Icon(
            imageVector = FeatherIcons.Cloud,
            contentDescription = stringResource(R.string.common_ai_providers),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(size)
        )
    }
}

/**
 * Render the brand logo icon based on the model name; if there is no match, the default CPU icon is displayed.
 */
@Composable
fun ModelLogoIcon(
    modelName: String,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    val key = modelBrandKey(modelName)
    val res = brandLogoRes(key)
    if (res != null) {
        Image(
            painter = painterResource(res),
            contentDescription = modelName,
            colorFilter = if (shouldTintModelLogo(key)) ColorFilter.tint(modelLogoTint()) else null,
            modifier = modifier.size(size)
        )
    } else {
        Icon(
            imageVector = FeatherIcons.Cpu,
            contentDescription = stringResource(R.string.provider_model_icon),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(size)
        )
    }
}
