package vyme.ai.agent.feature.settings.domain.service

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.settings.data.repository.ProviderKeyRotator
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.AdaptiveCardAction
import vyme.ai.agent.feature.settings.domain.model.AdaptiveCardElement
import vyme.ai.agent.feature.settings.domain.model.AdaptiveCardRoot
import vyme.ai.agent.feature.settings.domain.model.ActionButtonElement
import vyme.ai.agent.feature.settings.domain.model.BadgeElement
import vyme.ai.agent.feature.settings.domain.model.CardColor
import vyme.ai.agent.feature.settings.domain.model.CardPadding
import vyme.ai.agent.feature.settings.domain.model.ColumnElement
import vyme.ai.agent.feature.settings.domain.model.ColumnSetElement
import vyme.ai.agent.feature.settings.domain.model.ColumnWidth
import vyme.ai.agent.feature.settings.domain.model.ContainerElement
import vyme.ai.agent.feature.settings.domain.model.ContainerStyle
import vyme.ai.agent.feature.settings.domain.model.DashboardContext
import vyme.ai.agent.feature.settings.domain.model.DividerElement
import vyme.ai.agent.feature.settings.domain.model.FactItem
import vyme.ai.agent.feature.settings.domain.model.FactSetElement
import vyme.ai.agent.feature.settings.domain.model.FlowRowElement
import vyme.ai.agent.feature.settings.domain.model.ImageElement
import vyme.ai.agent.feature.settings.domain.model.MetricElement
import vyme.ai.agent.feature.settings.domain.model.ProgressBarElement
import vyme.ai.agent.feature.settings.domain.model.ProviderDashboardResult
import vyme.ai.agent.feature.settings.domain.model.RowElement
import vyme.ai.agent.feature.settings.domain.model.ScrollRowElement
import vyme.ai.agent.feature.settings.domain.model.SpacerElement
import vyme.ai.agent.feature.settings.domain.model.SpacingSize
import vyme.ai.agent.feature.settings.domain.model.StatusDotElement
import vyme.ai.agent.feature.settings.domain.model.TabElement
import vyme.ai.agent.feature.settings.domain.model.TabSetElement
import vyme.ai.agent.feature.settings.domain.model.TextBlockElement
import vyme.ai.agent.feature.settings.domain.model.TextSize
import vyme.ai.agent.feature.settings.domain.model.TextWeight
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.PathHomeResolver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProviderDashboardRunner @Inject constructor(
    private val commandEngine: CommandEngine,
    private val keyRotator: ProviderKeyRotator,
    private val workspaceRepository: WorkspaceRepository,
    private val fileAccess: FileAccessProvider,
    private val pathHomeResolver: PathHomeResolver
) {
    companion object {
        private const val TAG = "ProviderDashboardRunner"
        /** Custom script parameters are written to the fixed prefix of the environment variable, such as VYME_KEY_ACCOUNT_ID. */
        private const val PREFIX_SCRIPT_PARAM = "VYME_KEY_"
        private const val SCRIPT_TIMEOUT_MS = 15_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Parses standard Adaptive Card JSON output as [ProviderDashboardResult].
         */
        fun parseDashboardJson(rawOutput: String): ProviderDashboardResult {
            if (rawOutput.isBlank()) {
                return ProviderDashboardResult(AdaptiveCardRoot(), rawOutput)
            }

            val jsonSnippet = extractJsonSnippet(rawOutput)
                ?: throw IllegalArgumentException("No valid JSON structure found in the output: $rawOutput")

            val parsedElement = json.parseToJsonElement(jsonSnippet)
            val card = parseCardRoot(parsedElement)
            return ProviderDashboardResult(card = card, rawOutput = rawOutput)
        }

        private fun parseCardRoot(element: JsonElement): AdaptiveCardRoot {
            if (element is JsonObject) {
                val version = element["version"]?.primitiveStringOrNull() ?: "1.5"

                val compactElement = element["compact"]?.let { parseElement(it) }

                val bodyList = mutableListOf<AdaptiveCardElement>()
                val bodyArray = element["body"] as? JsonArray
                    ?: element["items"] as? JsonArray
                    ?: element["elements"] as? JsonArray
                if (bodyArray != null) {
                    for (item in bodyArray) {
                        parseElement(item)?.let { bodyList.add(it) }
                    }
                } else if (element["type"]?.primitiveStringOrNull() != "AdaptiveCard") {
                    // If the single object is not the AdaptiveCard root, it is directly parsed into a single element and put into the body
                    parseElement(element)?.let { bodyList.add(it) }
                }

                return AdaptiveCardRoot(
                    version = version,
                    compact = compactElement,
                    body = bodyList
                )
            } else if (element is JsonArray) {
                val bodyList = mutableListOf<AdaptiveCardElement>()
                for (item in element) {
                    parseElement(item)?.let { bodyList.add(it) }
                }
                return AdaptiveCardRoot(body = bodyList)
            }
            return AdaptiveCardRoot()
        }

        fun parseElement(element: JsonElement): AdaptiveCardElement? {
            val obj = element as? JsonObject ?: return null
            val type = obj["type"]?.primitiveStringOrNull()?.trim()?.lowercase() ?: "textblock"

            // visible field filtering: skip directly without rendering when false
            val visible = obj["visible"]?.primitiveBooleanOrNull()
            if (visible == false) return null

            return when (type) {
                "columnset", "columns" -> parseColumnSet(obj)
                "column" -> parseColumn(obj)
                "container", "box", "card" -> parseContainer(obj)
                "row" -> parseRow(obj)
                "flowrow", "flow", "wrap" -> parseFlowRow(obj)
                "scrollrow", "scroll" -> parseScrollRow(obj)
                "spacer" -> parseSpacer(obj)
                "image", "img", "icon" -> parseImage(obj)
                "tabset", "tabs" -> parseTabSet(obj)
                "tab" -> parseTab(obj)
                "button", "actionbutton", "action" -> parseActionButton(obj)
                "textblock", "text" -> parseTextBlock(obj)
                "progressbar", "progress" -> parseProgressBar(obj)
                "metric", "stat", "statblock" -> parseMetric(obj)
                "badge", "tag" -> parseBadge(obj)
                "statusdot", "dot" -> parseStatusDot(obj)
                "factset", "facts", "table" -> parseFactSet(obj)
                "divider", "separator", "hr" -> parseDivider(obj)
                else -> parseTextBlock(obj)
            }
        }

        private fun parseColumnSet(obj: JsonObject): ColumnSetElement {
            val columns = mutableListOf<ColumnElement>()
            val colsArray = obj["columns"] as? JsonArray
            if (colsArray != null) {
                for (col in colsArray) {
                    val colObj = col as? JsonObject ?: continue
                    columns.add(parseColumn(colObj))
                }
            }
            val spacing = SpacingSize.fromString(obj["spacing"]?.primitiveStringOrNull())
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["columnGap"])
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])
            val horizontalAlignment = (obj["horizontalAlignment"] ?: obj["horizontal_alignment"] ?: obj["align"])?.primitiveStringOrNull()

            return ColumnSetElement(
                columns = columns,
                spacing = spacing,
                gapDp = gapDp,
                padding = padding,
                margin = margin,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp,
                horizontalAlignment = horizontalAlignment
            )
        }

        private fun parseColumn(obj: JsonObject): ColumnElement {
            val width = ColumnWidth.fromString(obj["width"]?.primitiveStringOrNull())
            val separator = obj["separator"]?.primitiveBooleanOrNull() ?: false
            val spacing = SpacingSize.fromString(obj["spacing"]?.primitiveStringOrNull())
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["itemGap"])
            val padding = parsePadding(obj["padding"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])
            val minWidthDp = parseDpOrNull(obj["minWidth"] ?: obj["min_width"])
            val maxWidthDp = parseDpOrNull(obj["maxWidth"] ?: obj["max_width"])
            val verticalContentAlignment = (obj["verticalContentAlignment"] ?: obj["vertical_content_alignment"] ?: obj["verticalAlignment"])?.primitiveStringOrNull()
            val horizontalAlignment = (obj["horizontalAlignment"] ?: obj["horizontal_alignment"] ?: obj["align"])?.primitiveStringOrNull()

            val items = mutableListOf<AdaptiveCardElement>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return ColumnElement(
                width = width,
                separator = separator,
                spacing = spacing,
                gapDp = gapDp,
                padding = padding,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp,
                minWidthDp = minWidthDp,
                maxWidthDp = maxWidthDp,
                verticalContentAlignment = verticalContentAlignment,
                horizontalAlignment = horizontalAlignment,
                items = items
            )
        }

        private fun parseContainer(obj: JsonObject): ContainerElement {
            val style = ContainerStyle.fromString(obj["style"]?.primitiveStringOrNull())
            val bleed = obj["bleed"]?.primitiveBooleanOrNull() ?: false
            val spacing = SpacingSize.fromString(obj["spacing"]?.primitiveStringOrNull())
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["itemGap"])
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])
            val minWidthDp = parseDpOrNull(obj["minWidth"] ?: obj["min_width"])
            val maxWidthDp = parseDpOrNull(obj["maxWidth"] ?: obj["max_width"])
            val cornerRadiusDp = parseDpOrNull(obj["cornerRadius"] ?: obj["corner_radius"] ?: obj["radius"])

            val items = mutableListOf<AdaptiveCardElement>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return ContainerElement(
                style = style,
                bleed = bleed,
                spacing = spacing,
                gapDp = gapDp,
                padding = padding,
                margin = margin,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp,
                minWidthDp = minWidthDp,
                maxWidthDp = maxWidthDp,
                cornerRadiusDp = cornerRadiusDp,
                items = items
            )
        }

        private fun parseRow(obj: JsonObject): RowElement {
            val spacing = SpacingSize.fromString(obj["spacing"]?.primitiveStringOrNull())
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["itemGap"])
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])
            val verticalAlignment = (obj["verticalAlignment"] ?: obj["vertical_alignment"] ?: obj["align"])?.primitiveStringOrNull()

            val items = mutableListOf<AdaptiveCardElement>()
            val itemWeights = mutableListOf<Float?>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    val itemObj = item as? JsonObject
                    val weight = itemObj?.get("weight")?.primitiveDoubleOrNull()?.toFloat()
                    itemWeights.add(weight)
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return RowElement(
                spacing = spacing,
                gapDp = gapDp,
                padding = padding,
                margin = margin,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp,
                verticalAlignment = verticalAlignment,
                itemWeights = itemWeights,
                items = items
            )
        }

        private fun parseTextBlock(obj: JsonObject): TextBlockElement {
            val text = (obj["text"] ?: obj["value"] ?: obj["label"])?.primitiveStringOrNull().orEmpty()
            val sizeStr = obj["size"]?.primitiveStringOrNull()
            val size = TextSize.fromString(sizeStr)
            val fontSizeSp = parseSpOrNull(obj["fontSize"] ?: obj["font_size"] ?: if (sizeStr != null && sizeStr.any { it.isDigit() }) obj["size"] else null)
            val lineHeightSp = parseSpOrNull(obj["lineHeight"] ?: obj["line_height"])
            val weight = TextWeight.fromString(obj["weight"]?.primitiveStringOrNull())
            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val isSubtle = obj["isSubtle"]?.primitiveBooleanOrNull() ?: false
            val maxLines = obj["maxLines"]?.primitiveIntOrNull()
            val verticalAlignment = (obj["verticalAlignment"] ?: obj["vertical_alignment"])?.primitiveStringOrNull()
            val horizontalAlignment = (obj["horizontalAlignment"] ?: obj["horizontal_alignment"] ?: obj["align"])?.primitiveStringOrNull()
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])

            return TextBlockElement(
                text = text,
                size = size,
                fontSizeSp = fontSizeSp,
                lineHeightSp = lineHeightSp,
                weight = weight,
                color = color,
                isSubtle = isSubtle,
                maxLines = maxLines,
                verticalAlignment = verticalAlignment,
                horizontalAlignment = horizontalAlignment,
                padding = padding,
                margin = margin
            )
        }

        private fun parseProgressBar(obj: JsonObject): ProgressBarElement {
            var value = (obj["value"] ?: obj["percent"] ?: obj["progress"])?.primitiveDoubleOrNull()?.toFloat() ?: 0f
            if (value in 0.0001f..1.0f) {
                value *= 100f
            }
            value = value.coerceIn(0f, 100f)

            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val trackColor = obj["trackColor"]?.primitiveStringOrNull()
            val height = parseDpOrNull(obj["height"] ?: obj["heightDp"]) ?: 6
            val animated = obj["animated"]?.primitiveBooleanOrNull() ?: true
            val cornerRadiusDp = parseDpOrNull(obj["cornerRadius"] ?: obj["corner_radius"] ?: obj["radius"])
            val text = (obj["text"] ?: obj["label"])?.primitiveStringOrNull()
            val showPercent = obj["showPercent"]?.primitiveBooleanOrNull() ?: obj["show_percent"]?.primitiveBooleanOrNull() ?: false
            val textColor = CardColor.fromString(obj["textColor"]?.primitiveStringOrNull() ?: obj["text_color"]?.primitiveStringOrNull())
            val margin = parsePadding(obj["margin"])

            return ProgressBarElement(
                value = value,
                color = color,
                trackColor = trackColor,
                heightDp = height,
                animated = animated,
                cornerRadiusDp = cornerRadiusDp,
                text = text,
                showPercent = showPercent,
                textColor = if (textColor != CardColor.Default) textColor else null,
                margin = margin
            )
        }

        private fun parseMetric(obj: JsonObject): MetricElement {
            val label = (obj["label"] ?: obj["title"] ?: obj["name"])?.primitiveStringOrNull().orEmpty()
            val value = (obj["value"] ?: obj["amount"] ?: obj["text"] ?: obj["balance"])?.primitiveStringOrNull().orEmpty()
            val unit = obj["unit"]?.primitiveStringOrNull().orEmpty()
            val subText = (obj["subText"] ?: obj["sub_text"] ?: obj["info"] ?: obj["description"] ?: obj["detail"])?.primitiveStringOrNull().orEmpty()

            var percent = (obj["percent"] ?: obj["percentage"] ?: obj["progress"])?.primitiveDoubleOrNull()?.toFloat()
            if (percent != null && percent in 0.0001f..1.0f) {
                percent *= 100f
            }
            percent = percent?.coerceIn(0f, 100f)

            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val trend = obj["trend"]?.primitiveStringOrNull()

            return MetricElement(
                label = label,
                value = value,
                unit = unit,
                subText = subText,
                percent = percent,
                color = color,
                trend = trend
            )
        }

        private fun parseBadge(obj: JsonObject): BadgeElement {
            val text = (obj["text"] ?: obj["label"] ?: obj["value"])?.primitiveStringOrNull().orEmpty()
            val style = ContainerStyle.fromString(obj["style"]?.primitiveStringOrNull())
            val icon = obj["icon"]?.primitiveStringOrNull()
            return BadgeElement(text = text, style = style, icon = icon)
        }

        private fun parseStatusDot(obj: JsonObject): StatusDotElement {
            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val sizeDp = parseDpOrNull(obj["size"] ?: obj["sizeDp"]) ?: 6
            return StatusDotElement(color = color, sizeDp = sizeDp)
        }

        private fun parseFactSet(obj: JsonObject): FactSetElement {
            val facts = mutableListOf<FactItem>()
            val factsArray = obj["facts"] as? JsonArray ?: obj["items"] as? JsonArray
            if (factsArray != null) {
                for (item in factsArray) {
                    val fObj = item as? JsonObject ?: continue
                    val title = (fObj["title"] ?: fObj["label"] ?: fObj["key"])?.primitiveStringOrNull().orEmpty()
                    val value = (fObj["value"] ?: fObj["val"] ?: fObj["content"])?.primitiveStringOrNull().orEmpty()
                    if (title.isNotBlank() || value.isNotBlank()) {
                        facts.add(FactItem(title = title, value = value))
                    }
                }
            }
            return FactSetElement(facts = facts)
        }

        private fun parseDivider(obj: JsonObject): DividerElement {
            val spacing = SpacingSize.fromString(obj["spacing"]?.primitiveStringOrNull())
            return DividerElement(spacing = spacing)
        }

        private fun parseSpacer(obj: JsonObject): SpacerElement {
            val heightDp = parseDpOrNull(obj["height"] ?: obj["heightDp"])
            val widthDp = parseDpOrNull(obj["width"] ?: obj["widthDp"])
            val weight = obj["weight"]?.primitiveDoubleOrNull()?.toFloat()
            return SpacerElement(heightDp = heightDp, widthDp = widthDp, weight = weight)
        }

        private fun parseFlowRow(obj: JsonObject): FlowRowElement {
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["itemGap"])
            val verticalGapDp = parseDpOrNull(obj["verticalGap"] ?: obj["vertical_gap"])
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])

            val items = mutableListOf<AdaptiveCardElement>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return FlowRowElement(
                items = items,
                gapDp = gapDp,
                verticalGapDp = verticalGapDp,
                padding = padding,
                margin = margin,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp
            )
        }

        private fun parseScrollRow(obj: JsonObject): ScrollRowElement {
            val gapDp = parseDpOrNull(obj["gap"] ?: obj["itemGap"])
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val minHeightDp = parseDpOrNull(obj["minHeight"] ?: obj["min_height"])
            val maxHeightDp = parseDpOrNull(obj["maxHeight"] ?: obj["max_height"])

            val items = mutableListOf<AdaptiveCardElement>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return ScrollRowElement(
                items = items,
                gapDp = gapDp,
                padding = padding,
                margin = margin,
                minHeightDp = minHeightDp,
                maxHeightDp = maxHeightDp
            )
        }

        private fun parseImage(obj: JsonObject): ImageElement {
            val icon = (obj["icon"] ?: obj["name"])?.primitiveStringOrNull()
            val sizeDp = parseDpOrNull(obj["size"] ?: obj["sizeDp"]) ?: 16
            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            return ImageElement(
                icon = icon,
                sizeDp = sizeDp,
                color = color,
                padding = padding,
                margin = margin
            )
        }

        private fun parseTabSet(obj: JsonObject): TabSetElement {
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            val tabPosition = obj["tabPosition"]?.primitiveStringOrNull()
            val tabStyle = obj["tabStyle"]?.primitiveStringOrNull()
            val indicatorColor = CardColor.fromString(obj["indicatorColor"]?.primitiveStringOrNull())
                .takeIf { it != CardColor.Default }
            val tabBackgroundColor = CardColor.fromString(obj["tabBackgroundColor"]?.primitiveStringOrNull())
                .takeIf { it != CardColor.Default }
            val tabContentColor = CardColor.fromString(obj["tabContentColor"]?.primitiveStringOrNull())
                .takeIf { it != CardColor.Default }
            val cornerRadiusDp = parseDpOrNull(obj["cornerRadius"] ?: obj["corner_radius"])
            val tabs = mutableListOf<TabElement>()
            val tabsArray = obj["tabs"] as? JsonArray
            if (tabsArray != null) {
                for (tab in tabsArray) {
                    val tabObj = tab as? JsonObject ?: continue
                    parseTab(tabObj)?.let { tabs.add(it) }
                }
            }
            return TabSetElement(
                tabs = tabs,
                tabPosition = tabPosition,
                tabStyle = tabStyle,
                indicatorColor = indicatorColor,
                tabBackgroundColor = tabBackgroundColor,
                tabContentColor = tabContentColor,
                cornerRadiusDp = cornerRadiusDp,
                padding = padding,
                margin = margin
            )
        }

        private fun parseTab(obj: JsonObject): TabElement? {
            val label = (obj["label"] ?: obj["title"] ?: obj["name"])?.primitiveStringOrNull().orEmpty()
            if (label.isBlank()) return null
            val icon = obj["icon"]?.primitiveStringOrNull()
            val badge = obj["badge"]?.primitiveStringOrNull()
            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
                .takeIf { it != CardColor.Default }
            val items = mutableListOf<AdaptiveCardElement>()
            val itemsArray = obj["items"] as? JsonArray ?: obj["body"] as? JsonArray
            if (itemsArray != null) {
                for (item in itemsArray) {
                    parseElement(item)?.let { items.add(it) }
                }
            }
            return TabElement(label = label, icon = icon, badge = badge, color = color, items = items)
        }

        private fun parseActionButton(obj: JsonObject): ActionButtonElement? {
            val title = (obj["title"] ?: obj["label"])?.primitiveStringOrNull().orEmpty()
            if (title.isBlank()) return null
            val type = obj["type"]?.primitiveStringOrNull()?.trim()?.lowercase() ?: "button"
            val actionType = when {
                type.contains("openurl") || type == "url" || type == "link" -> "openUrl"
                type.contains("copy") -> "copy"
                type.contains("refresh") -> "refresh"
                else -> {
                    val action = obj["action"]?.primitiveStringOrNull()?.trim()?.lowercase()
                    when {
                        action == "copy" || action == "copyToClipboard" -> "copy"
                        action == "refresh" || action == "reload" -> "refresh"
                        else -> "openUrl"
                    }
                }
            }
            val url = obj["url"]?.primitiveStringOrNull()
            val value = (obj["value"] ?: obj["text"])?.primitiveStringOrNull()
            val icon = obj["icon"]?.primitiveStringOrNull()
            val style = ContainerStyle.fromString(obj["style"]?.primitiveStringOrNull())
            val color = CardColor.fromString(obj["color"]?.primitiveStringOrNull())
            val padding = parsePadding(obj["padding"])
            val margin = parsePadding(obj["margin"])
            return ActionButtonElement(
                title = title,
                actionType = actionType,
                url = url,
                value = value,
                icon = icon,
                style = style,
                color = color,
                padding = padding,
                margin = margin
            )
        }

        private fun parseDpOrNull(element: JsonElement?): Int? {
            if (element == null) return null
            val num = element.primitiveIntOrNull() ?: element.primitiveDoubleOrNull()?.toInt()
            if (num != null) return num
            val str = element.primitiveStringOrNull()?.trim()?.lowercase() ?: return null
            val clean = str.removeSuffix("dp").removeSuffix("px").trim()
            return clean.toIntOrNull() ?: clean.toDoubleOrNull()?.toInt()
        }

        private fun parseSpOrNull(element: JsonElement?): Float? {
            if (element == null) return null
            val num = element.primitiveDoubleOrNull()?.toFloat() ?: element.primitiveIntOrNull()?.toFloat()
            if (num != null) return num
            val str = element.primitiveStringOrNull()?.trim()?.lowercase() ?: return null
            val clean = str.removeSuffix("sp").removeSuffix("px").removeSuffix("pt").trim()
            return clean.toFloatOrNull()
        }

        private fun parsePadding(element: JsonElement?): CardPadding? {
            if (element == null) return null
            val single = parseDpOrNull(element)
            if (single != null) {
                return CardPadding.all(single)
            }
            if (element is JsonArray) {
                val list = element.mapNotNull { parseDpOrNull(it) }
                return when (list.size) {
                    1 -> CardPadding.all(list[0])
                    2 -> CardPadding.symmetric(vertical = list[0], horizontal = list[1])
                    3 -> CardPadding(top = list[0], right = list[1], bottom = list[2], left = list[1])
                    4 -> CardPadding(top = list[0], right = list[1], bottom = list[2], left = list[3])
                    else -> null
                }
            }
            if (element is JsonObject) {
                val v = parseDpOrNull(element["vertical"] ?: element["v"])
                val h = parseDpOrNull(element["horizontal"] ?: element["h"])
                val top = parseDpOrNull(element["top"] ?: element["t"]) ?: v ?: 0
                val right = parseDpOrNull(element["right"] ?: element["r"]) ?: h ?: 0
                val bottom = parseDpOrNull(element["bottom"] ?: element["b"]) ?: v ?: 0
                val left = parseDpOrNull(element["left"] ?: element["l"]) ?: h ?: 0
                return CardPadding(top = top, right = right, bottom = bottom, left = left)
            }
            return null
        }

        private fun JsonElement.primitiveStringOrNull(): String? {
            return (this as? JsonPrimitive)?.content
        }

        private fun JsonElement.primitiveDoubleOrNull(): Double? {
            return (this as? JsonPrimitive)?.doubleOrNull
        }

        private fun JsonElement.primitiveBooleanOrNull(): Boolean? {
            return (this as? JsonPrimitive)?.booleanOrNull
        }

        private fun JsonElement.primitiveIntOrNull(): Int? {
            return (this as? JsonPrimitive)?.intOrNull
        }

        private fun extractJsonSnippet(text: String): String? {
            val firstObj = text.indexOf('{')
            val firstArr = text.indexOf('[')

            val start = when {
                firstObj >= 0 && firstArr >= 0 -> minOf(firstObj, firstArr)
                firstObj >= 0 -> firstObj
                firstArr >= 0 -> firstArr
                else -> return null
            }

            val lastObj = text.lastIndexOf('}')
            val lastArr = text.lastIndexOf(']')
            val end = maxOf(lastObj, lastArr)

            if (end <= start) return null
            return text.substring(start, end + 1).trim()
        }
    }

    /**
     * Get a list of all available script file names under the script directory `~/.vyme/scripts`. Accessed via [FileAccessProvider],
     * follows the current execution environment (locally to the App private directory, and remotely to `.vyme/scripts` under the server home).
     */
    fun listAvailableScripts(): List<String> {
        val scriptsDir = "${pathHomeResolver.vymeRoot()}/scripts"
        fileAccess.mkdirs(scriptsDir)
        return fileAccess.listFiles(scriptsDir)
            .filter { !it.isDirectory && !it.name.startsWith(".") }
            .map { it.name }
            .sorted()
    }

    /**
     * Execute the provider’s custom panel script and parse the returned results.
     */
    suspend fun runScript(
        provider: AIProviderConfig,
        scriptPathOverride: String? = null,
        context: DashboardContext? = null
    ): Result<ProviderDashboardResult> = runCatching {
        val rawPath = (scriptPathOverride ?: provider.dashboardScriptPath).trim()
        if (rawPath.isBlank()) {
            return@runCatching ProviderDashboardResult()
        }

        // Parse the path in the container
        val targetPath = resolveContainerScriptPath(rawPath)

        // Construct environment variables and execute commands
        val envPrefix = buildEnvPrefix(provider, context)
        val execCmd = buildExecCommand(targetPath)
        val fullCommand = "$envPrefix $execCmd"

        FileLogger.i(TAG, "Execute panel script provider=${provider.name} targetPath=$targetPath model=${context?.model}")
        // The workspace path must be passed: proot relies on it to bind the current workspace to /root/workspace in the container.
        // Otherwise, accessing workspace files (such as .vyme/progress.json) in the script will fall into the empty directory of rootfs.
        val result = commandEngine.runCommandSyncUnbounded(
            fullCommand,
            projectPath = workspaceRepository.currentPath(),
            timeoutMs = SCRIPT_TIMEOUT_MS
        )
        val output = result.output.trim()

        if (result.exitCode != null && result.exitCode != 0) {
            FileLogger.w(TAG, "Custom panel script execution non-zero exit code=${result.exitCode} output=$output")
            throw IllegalStateException("Script exit code: ${result.exitCode}\n$output")
        }

        parseDashboardJson(output)
    }

    /** Parse the script path given by user/list into the absolute path in the current execution environment (home changes with local/remote, do not hardcode /root). */
    private fun resolveContainerScriptPath(path: String): String {
        val root = pathHomeResolver.vymeRoot()
        return when {
            path.startsWith("/") -> path
            path.startsWith("~/") -> pathHomeResolver.expandHome(path)
            path.startsWith(".vyme/scripts/") -> "$root/${path.removePrefix(".vyme/")}"
            path.startsWith("scripts/") -> "$root/$path"
            else -> "$root/scripts/$path"
        }
    }

    private fun buildEnvPrefix(provider: AIProviderConfig, context: DashboardContext? = null): String {
        fun escape(value: String): String {
            return "'" + value.replace("'", "'\\''") + "'"
        }
        val effectiveModel = context?.model?.ifBlank { null }
            ?: provider.selectedModel.ifBlank { provider.defaultModel }
        // Check the currently active Key in multi-Key mode, otherwise the panel will report the balance of a Key that has been removed.
        val effectiveApiKey = keyRotator.currentKey(provider) ?: provider.apiKey

        val envs = mutableListOf(
            "VYME_PROVIDER_ID=${escape(provider.id)}",
            "VYME_PROVIDER_NAME=${escape(provider.name)}",
            "VYME_PROVIDER_TYPE=${escape(provider.type.name)}",
            "VYME_PROVIDER_API_KEY=${escape(effectiveApiKey)}",
            "VYME_PROVIDER_BASE_URL=${escape(provider.baseUrl)}",
            "VYME_PROVIDER_DEFAULT_MODEL=${escape(provider.defaultModel)}",
            "VYME_PROVIDER_SELECTED_MODEL=${escape(provider.selectedModel)}",
            "VYME_MODEL=${escape(effectiveModel)}"
        )

        // Custom script parameters: injected as VYME_KEY_<KEY> environment variable according to provider configuration,
        // value supports placeholder references such as {{PROVIDER_API_KEY}} / {{BASE_URL}} to avoid repeated filling in of sensitive information.
        provider.scriptParams.forEach { (key, rawValue) ->
            if (key.isBlank()) return@forEach
            val envKey = "VYME_KEY_" + sanitizeEnvKey(key)
            if (envKey == PREFIX_SCRIPT_PARAM) return@forEach
            val resolved = resolveScriptParamPlaceholders(rawValue, provider, effectiveApiKey, effectiveModel)
            envs.add("$envKey=${escape(resolved)}")
        }

        if (context != null) {
            envs.add("VYME_WORKSPACE=${escape(context.workspacePath)}")
            envs.add("VYME_WORKSPACE_NAME=${escape(context.workspaceName)}")
            envs.add("VYME_SESSION_ID=${escape(context.sessionId)}")
            envs.add("VYME_LAST_INPUT_TOKENS=${context.lastInputTokens}")
            envs.add("VYME_LAST_OUTPUT_TOKENS=${context.lastOutputTokens}")
            envs.add("VYME_LAST_CACHED_TOKENS=${context.lastCachedTokens}")
            envs.add("VYME_TOTAL_INPUT_TOKENS=${context.totalInputTokens}")
            envs.add("VYME_TOTAL_OUTPUT_TOKENS=${context.totalOutputTokens}")
            envs.add("VYME_MODEL_CONTEXT_TOKENS=${context.modelContextTokens}")
            envs.add("VYME_MODEL_MAX_INPUT_TOKENS=${context.modelMaxInputTokens}")
            envs.add("VYME_MODEL_MAX_OUTPUT_TOKENS=${context.modelMaxOutputTokens}")
            envs.add("VYME_MODEL_INPUT_COST_USD_PER_M=${context.modelInputCostUsdPerM}")
            envs.add("VYME_MODEL_OUTPUT_COST_USD_PER_M=${context.modelOutputCostUsdPerM}")
            envs.add("VYME_MODEL_CACHE_READ_COST_USD_PER_M=${context.modelCacheReadCostUsdPerM}")
            envs.add("VYME_MODEL_SUPPORTS_TOOLS=${context.modelSupportsTools}")
            envs.add("VYME_MODEL_SUPPORTS_VISION=${context.modelSupportsVision}")
            envs.add("VYME_MODEL_SUPPORTS_REASONING=${context.modelSupportsReasoning}")
            envs.add("VYME_MESSAGE_COUNT=${context.messageCount}")
            envs.add("VYME_AGENT_STATE=${escape(context.agentState)}")
            envs.add("VYME_SESSION_MODE=${escape(context.sessionMode)}")
            envs.add("VYME_REASONING_EFFORT=${escape(context.reasoningEffort)}")
            envs.add("VYME_REFRESH_REASON=${escape(context.refreshReason)}")
        }

        return envs.joinToString(" ")
    }

    /** Transform the parameter Key filled in by the user into a legal environment variable name segment (uppercase, only letters/numbers/underscores are retained). */
    private fun sanitizeEnvKey(key: String): String =
        key.trim().uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' }

    /** Parse the {{...}} placeholders in script parameter values ​​and reference the current provider configuration to avoid repeated filling in of sensitive information. */
    private fun resolveScriptParamPlaceholders(
        raw: String,
        provider: AIProviderConfig,
        effectiveApiKey: String,
        effectiveModel: String
    ): String {
        var out = raw
        val placeholders = mapOf(
            "{{PROVIDER_API_KEY}}" to effectiveApiKey,
            "{{PROVIDER_ID}}" to provider.id,
            "{{PROVIDER_NAME}}" to provider.name,
            "{{PROVIDER_TYPE}}" to provider.type.name,
            "{{BASE_URL}}" to provider.baseUrl,
            "{{DEFAULT_MODEL}}" to provider.defaultModel,
            "{{SELECTED_MODEL}}" to provider.selectedModel,
            "{{MODEL}}" to effectiveModel
        )
        for ((token, value) in placeholders) {
            out = out.replace(token, value)
        }
        return out
    }

    private fun buildExecCommand(targetPath: String): String {
        val lower = targetPath.lowercase()
        return when {
            lower.endsWith(".py") -> "python3 \"$targetPath\""
            lower.endsWith(".js") -> "node \"$targetPath\""
            lower.endsWith(".sh") || lower.endsWith(".bash") -> "bash \"$targetPath\""
            else -> "if [ -x \"$targetPath\" ]; then \"$targetPath\"; else bash \"$targetPath\"; fi"
        }
    }
}
