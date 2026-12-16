package dev.jayms.net;

import dev.jayms.ShaderProgram;
import dev.jayms.VoxelModelRenderer;
import dev.jayms.player.PlayerModel;
import java.util.*;
import java.util.function.Predicate;

/** Presentation only. Never prune the roster used for interactions. */
public record CrowdView(List<Protocol.Pose> full, List<Protocol.Pose> simple, int hiddenNear) {
    public static final CrowdView EMPTY = new CrowdView(List.of(), List.of(), 0);

    public static CrowdView select(Protocol.Pose eye, Collection<Protocol.Pose> actors, boolean mixed) {
        if (!mixed) return new CrowdView(List.copyOf(actors), List.of(), 0);
        var sorted = new ArrayList<>(actors);
        sorted.sort(Comparator.comparingDouble((Protocol.Pose p) -> distance(eye,p))
                .thenComparingInt(Protocol.Pose::id));
        int split = Math.min(sorted.size(), DetailBudget.NEAR);
        int end = Math.min(sorted.size(), DetailBudget.NEAR + DetailBudget.FAR);
        int near = end;
        while (near < sorted.size() && distance(eye,sorted.get(near)) <= 256) near++;
        return new CrowdView(List.copyOf(sorted.subList(0,split)),
                List.copyOf(sorted.subList(split,end)), near-end);
    }

    private static double distance(Protocol.Pose a, Protocol.Pose b) {
        double x=(double)a.x()-b.x(), y=(double)a.y()-b.y(), z=(double)a.z()-b.z();
        return x*x+y*y+z*z;
    }

    public static CrowdView draw(MultiplayerClient client, Protocol.Pose eye, long now,
            Predicate<Protocol.Pose> mounted, PlayerModel rig, ShaderProgram shader, VoxelModelRenderer models) {
        var poses = new ArrayList<Protocol.Pose>();
        for (var remote : client.remotePlayers.values()) {
            var pose = remote.sample(now);
            if (pose != null) poses.add(pose);
        }
        var view = select(eye, poses, SessionProfile.mixed(client.serverProtocol));
        for (var pose : view.full) {
            if (mounted.test(pose)) rig.renderRider(pose, shader, models);
            else rig.render(pose, shader, models);
        }
        for (var pose : view.simple) rig.renderSimple(pose, mounted.test(pose), shader);
        return view;
    }
}
