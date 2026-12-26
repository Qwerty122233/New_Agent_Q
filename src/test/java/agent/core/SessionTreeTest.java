package agent.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionTreeTest {

    @Test
    void forksAndRewindsWithoutDeletingOldTurns() {
        Message.User u1 = new Message.User("q1");
        Message.Assistant a1 = new Message.Assistant("ans1", List.of());
        Message.User u2Old = new Message.User("old q2");
        Message.User u2New = new Message.User("new q2");

        List<SessionTree.Node> nodes = List.of(
                new SessionTree.Node("n1", null, u1),
                new SessionTree.Node("n2", "n1", a1),
                new SessionTree.Node("n3", "n2", u2Old),
                new SessionTree.Node("n4", "n2", u2New) // 分叉回 n2，旧的 n3 仍在树里
        );

        assertEquals(List.of(u1, a1, u2Old), SessionTree.activeChain(nodes, 2));
        assertEquals(List.of(u1, a1, u2New), SessionTree.activeChain(nodes, 3));
    }

    @Test
    void resolvesTrueUuidBeforeMatchingFingerprint() {
        Message.User target = new Message.User("collision-target");
        String fp = SessionTree.fingerprint(target);
        Message.User decoy = new Message.User("decoy");

        // 即使某条旧消息的指纹碰巧等于链接字符串，真 uuid 也必须胜出（第一遍查找）
        List<SessionTree.Node> nodes = List.of(
                new SessionTree.Node(null, null, target),     // index 0：指纹等于 fp
                new SessionTree.Node(fp, "ignored", decoy),   // index 1：真 uuid 等于 fp
                new SessionTree.Node("child", fp, new Message.User("child"))
        );

        assertEquals(1, SessionTree.parentIndex(nodes, 2));
    }
}
