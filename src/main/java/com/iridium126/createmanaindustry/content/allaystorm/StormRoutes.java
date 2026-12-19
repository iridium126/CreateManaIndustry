package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.*;
import net.minecraft.world.phys.Vec3;

/** Sparse wheel graph. Recompute only on membership or drive changes, never for pose updates. */
final class StormRoutes {
    record Wheel(UUID body, Vec3 point, int rpm) {}
    record Edge(int a, int b, double cost) {}
    final List<Edge> edges = new ArrayList<>();
    private final int[][] next;

    StormRoutes(List<Wheel> wheels) {
        int n=wheels.size();
        next=new int[n][n];
        var distance=new double[n][n];
        var candidates=new ArrayList<Edge>();
        int[] root=new int[n], degree=new int[n];
        for (int i=0;i<n;i++) {
            root[i]=i;
            Arrays.fill(distance[i],Double.POSITIVE_INFINITY);
            Arrays.fill(next[i],-1);
            distance[i][i]=0;
            var a=wheels.get(i);
            for (int j=0;j<i;j++) {
                var b=wheels.get(j);
                if (a.body.equals(b.body) || (long)a.rpm*b.rpm<=0) continue;
                candidates.add(new Edge(j,i,Math.max(1,a.point.distanceTo(b.point))));
            }
        }
        candidates.sort(Comparator.comparingDouble(Edge::cost));
        // Connect each component first, then add short alternate links for leaves.
        for (var e : candidates) {
            int a=root[e.a], b=root[e.b];
            if (a==b) continue;
            for (int k=0;k<n;k++) if (root[k]==b) root[k]=a;
            edges.add(e);
            degree[e.a]++;
            degree[e.b]++;
        }
        for (var e : candidates) if ((degree[e.a]<2 || degree[e.b]<2) && !edges.contains(e)) {
            edges.add(e);
            degree[e.a]++;
            degree[e.b]++;
        }
        for (var e : edges) {
            distance[e.a][e.b]=distance[e.b][e.a]=e.cost;
            next[e.a][e.b]=e.b;
            next[e.b][e.a]=e.a;
        }
        for (int k=0;k<n;k++) for (int i=0;i<n;i++) for (int j=0;j<n;j++) {
            double via=distance[i][k]+distance[k][j];
            if (via<distance[i][j]) {
                distance[i][j]=via;
                next[i][j]=next[i][k];
            }
        }
    }

    int next(int a,int b) { return next[a][b]; }
}
