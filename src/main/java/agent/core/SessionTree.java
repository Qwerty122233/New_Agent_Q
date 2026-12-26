package agent.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

// 树形会话分支与回溯（对应 wudao core/src/session/branch.ts）。
// 踩坑根因：旧消息没有 uuid 时用内容指纹当 key；如果单遍查找时某条旧消息的内容指纹
// 刚好和 parentUuid 撞车，就会跳错父节点。
// 修法：两遍查找——优先精确匹配真 uuid，找不到再回落到离它最近的前驱内容指纹。
public final class SessionTree {

    public record Node(String uuid, String parentUuid, Message message) {
        public String key() {
            return (uuid != null && !uuid.isBlank()) ? uuid : fingerprint(message);
        }
    }

    private SessionTree() {
    }

    public static String fingerprint(Message message) {
        String raw = message.getClass().getSimpleName() + ":" + message;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return "fp-" + HexFormat.of().formatHex(hash, 0, 8);
        } catch (Exception e) {
            return "fp-" + raw.hashCode();
        }
    }

    // 解析 childIndex 的父节点下标；找不到返回 -1（根节点）。
    public static int parentIndex(List<Node> nodes, int childIndex) {
        if (childIndex <= 0 || childIndex >= nodes.size()) {
            return -1;
        }
        String parentLink = nodes.get(childIndex).parentUuid();
        if (parentLink == null || parentLink.isBlank()) {
            return childIndex - 1; // 没有显式 parentUuid 时，默认接在上一条文件顺序节点后
        }
        // 第一遍：精确匹配真实 uuid（uuid 唯一，绝不能被内容指纹遮蔽）
        for (int i = 0; i < childIndex; i++) {
            if (parentLink.equals(nodes.get(i).uuid())) {
                return i;
            }
        }
        // 第二遍：回落匹配离它最近的前驱内容指纹
        for (int i = childIndex - 1; i >= 0; i--) {
            if (parentLink.equals(fingerprint(nodes.get(i).message()))) {
                return i;
            }
        }
        return childIndex - 1; // 损坏/手改链接时保守回落前一条
    }

    // 从指定叶子节点 tipIndex 沿父链回溯到根，返回正序的消息链（/rewind 和分叉用）。
    public static List<Message> activeChain(List<Node> nodes, int tipIndex) {
        if (nodes == null || nodes.isEmpty() || tipIndex < 0 || tipIndex >= nodes.size()) {
            return List.of();
        }
        List<Message> reversed = new ArrayList<>();
        int cur = tipIndex;
        while (cur >= 0) {
            reversed.add(nodes.get(cur).message());
            cur = parentIndex(nodes, cur);
        }
        Collections.reverse(reversed);
        return reversed;
    }
}
