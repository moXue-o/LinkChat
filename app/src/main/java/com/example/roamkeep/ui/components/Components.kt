package com.example.roamkeep.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.roamkeep.R
import com.example.roamkeep.ui.state.StatusTone
import com.example.roamkeep.ui.theme.JetchatDimens

/**
 * Jetchat 风格公共组件：品牌 Logo、圆形字母头像、属性行、分组卡片、空状态等。
 * 颜色全部来自 MaterialTheme.colorScheme，不硬编码色值。
 */

/** 把 base64 的头像图片解成 ImageBitmap；格式不对或为空返回 null（回退字母头像）。 */
private fun decodeAvatar(b64: String): ImageBitmap? {
    if (b64.length < 16) return null
    return try {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        if (bytes.isEmpty()) return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

/** Jetchat 官方双气泡 Logo（黄 + 蓝，自带品牌色，不走 tint）。 */
@Composable
fun JetchatLogo(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    Image(
        painter = painterResource(id = R.drawable.ic_jetchat),
        contentDescription = null,
        modifier = modifier.size(size)
    )
}

/** 状态色调映射：已连接用主色，进行中用 secondary（靛蓝），错误用 error。 */
@Composable
fun toneColor(tone: StatusTone): Color = when (tone) {
    StatusTone.CONNECTED -> MaterialTheme.colorScheme.primary
    StatusTone.PENDING -> MaterialTheme.colorScheme.secondary
    StatusTone.ERROR -> MaterialTheme.colorScheme.error
    StatusTone.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 圆形头像（Jetchat InitialAvatar）：
 * 有自定义头像（base64 JPEG）时显示图片，没有时回落为 primaryContainer 底 + 首字母。
 */
@Composable
fun InitialAvatar(
    name: String,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
    avatarColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    avatarB64: String = ""
) {
    val avatarBitmap = remember(avatarB64) { decodeAvatar(avatarB64) }
    if (avatarBitmap != null) {
        Image(
            bitmap = avatarBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
        )
        return
    }
    Box(
        modifier = modifier
            .size(size)
            .background(avatarColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = name.trim().take(1).ifEmpty { "友" },
            style = when {
                size >= 100.dp -> MaterialTheme.typography.headlineMedium
                size >= 72.dp -> MaterialTheme.typography.headlineSmall
                size >= 40.dp -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            },
            color = contentColor
        )
    }
}

/** 分区小标题（Jetchat DrawerItemHeader 的语言）：低对比、加粗、略宽字距。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 20.dp)
    )
}

/** 分组容器：24dp 大圆角、surface 底，在 surfaceContainer 页面底色上形成柔和层次。 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column {
            content()
        }
    }
}

/** Jetchat ProfileProperty：分割线 + 小标签 + 大值，左对齐。 */
@Composable
fun ProfileProperty(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 16.dp)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value.ifBlank { "暂无数据" },
            style = MaterialTheme.typography.bodyLarge,
            color = valueColor
        )
    }
}

/** Jetchat 属性行：小标签（bodySmall onSurfaceVariant）+ 值（bodyLarge）。 */
@Composable
fun InfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value.ifBlank { "暂无数据" },
            style = MaterialTheme.typography.bodyLarge,
            color = valueColor
        )
    }
}

/** 可点击入口行：圆形图标底 + 标题 + 说明 + 箭头。 */
@Composable
fun EntryRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Normal
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(JetchatDimens.iconSm)
        )
    }
}

/** 细分割线，低对比度。 */
@Composable
fun ThinDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    )
}

/** 空状态（Jetchat 风格）：居中大圆头像 + 标题 + 说明 + 按钮。 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    primaryText: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    avatarName: String? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // 与 Jetchat 最新版消息头像相同的双环头像
        Box(
            modifier = Modifier
                .size(124.dp)
                .background(MaterialTheme.colorScheme.surface, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            InitialAvatar(name = avatarName ?: title, size = 112.dp)
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (primaryText != null && onPrimary != null) {
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onPrimary,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(primaryText) }
        }
        if (secondaryText != null && onSecondary != null) {
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onSecondary) { Text(secondaryText) }
        }
    }
}
