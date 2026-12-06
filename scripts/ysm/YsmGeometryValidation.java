import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometry;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometryIO;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmBakedGeometry;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometryJson;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometryReader;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometry.*;

/** Standalone boundary tests, independent of native YSM availability. */
public final class YsmGeometryValidation {
    private static final String DIGEST = "a".repeat(64);
    public static void main(String[] args) {
        Cube cube = Cube.empty();
        var mutable = new ArrayList<Cube>();
        mutable.add(cube);
        Group bone = bone("root", mutable, List.of());
        mutable.clear();
        check(bone.cubes().size() == 1, "defensive list copy");
        check(bone.equals(bone("root", List.of(cube), List.of())), "value equality");
        rejects(() -> bone.cubes().clear());
        Group root = root("main.json", List.of(bone));
        check(YsmGeometry.validateRoots(List.of(root), Set.of(root.root().identity())).equals(DIGEST), "complete provenance");
        check(YsmGeometry.validateRoots(List.of(root("main.json", List.of())), Set.of(root.root().identity())).equals(DIGEST), "empty geometry");
        rejects(() -> YsmGeometry.validateRoots(List.of(root, root), Set.of(root.root().identity())));
        rejects(() -> YsmGeometry.validateRoots(List.of(root), Set.of(root.root().identity(), "other.json")));
        rejects(() -> YsmGeometry.validateRoots(List.of(root("main.json", List.of(bone, bone))), Set.of(root.root().identity())));
        rejects(() -> bone("nested", List.of(), List.of(root)));
        rejects(() -> new Root(DIGEST, "../outside.json", 64, 64, "{}"));
        rejects(() -> new Vector(Double.NaN, 0, 0));
        rejects(() -> new Face(0, 0, 1, 1, 45, true));
        // The former numeric node/depth quotas were removed. Check bounded, practical
        // inputs beyond those small limits without attempting an allocation near Integer.MAX_VALUE.
        Group deep = bone("leaf", Collections.nCopies(4_097, cube), List.of());
        for (int i = 0; i < 128; i++) deep = bone("b" + i, List.of(), List.of(deep));
        var afterDeepRoundTrip = YsmGeometryIO.decodeGroup(YsmGeometryIO.encodeGroup(deep));
        for (int i = 127; i >= 0; i--) {
            check(afterDeepRoundTrip.name().equals("b" + i), "deep hierarchy order");
            afterDeepRoundTrip = afterDeepRoundTrip.children().getFirst();
        }
        check(afterDeepRoundTrip.cubes().size() == 4_097, "large geometry round trip");
        check(YsmGeometryIO.decodeCube(YsmGeometryIO.encodeCube(cube)).equals(cube), "cube binary round trip");
        byte[] encoded = YsmGeometryIO.encodeGroup(root);
        check(YsmGeometryIO.decodeGroup(encoded).equals(root), "root binary round trip");
        for (int length = 0; length < encoded.length; length++) {
            byte[] truncated = java.util.Arrays.copyOf(encoded, length);
            rejects(() -> YsmGeometryIO.decodeGroup(truncated));
        }
        rejects(() -> YsmGeometryIO.decodeGroup(java.util.Arrays.copyOf(encoded, encoded.length + 1)));
        byte[] wrongVersion = encoded.clone(); wrongVersion[0] = (byte) 0xff;
        rejects(() -> YsmGeometryIO.decodeGroup(wrongVersion));
        Cube hiddenCube = new Cube(new Vector(3, 0, 0), cube.size(), cube.pivot(), cube.rotation(), cube.scale(),
                cube.inflate(), false, cube.faces(), "{}");
        Group hiddenBone = new Group("hidden", Vector.ZERO, Vector.ZERO, Vector.ONE, false,
                List.of(cube, hiddenCube), List.of(), null, "{}");
        Group multipleGeometries = new Group("models/main.json", Vector.ZERO, Vector.ZERO, Vector.ONE, true,
                List.of(), List.of(hiddenBone), new Root(DIGEST, "models/main.json", 64, 64, "{}"),
                "{\"minecraft:geometry\":[{}, {\"description\":{\"identifier\":\"geometry.unedited\"},\"bones\":[]}]}");
        String exported = YsmGeometryJson.write(multipleGeometries).toString();
        Group recovered = YsmGeometryReader.read(DIGEST, "models/main.json", exported);
        check(recovered.children().getFirst().cubes().size() == 2, "hidden cubes preserved");
        check(!recovered.children().getFirst().visible(), "hidden group preserved");
        check(recovered.children().getFirst().cubes().getFirst().visible()
                && !recovered.children().getFirst().cubes().get(1).visible(), "cube visibility and order preserved");
        check(com.iridium126.createmanaindustry.compat.ysm.model.YsmJson.object(exported)
                .getAsJsonArray("minecraft:geometry").size() == 2, "additional geometry preserved");
        bakedCuboid();
        System.out.println("PASS: immutable values, root identity, deep geometry, visibility, additional entries and baked UVs");
    }

    private static void bakedCuboid() {
        // Independent fixture: native blocks with six axis-aligned faces and normalized UVs.
        double[] half = {2.0 / 16, 3.0 / 16, 5.0 / 16};
        var faces = new ArrayList<YsmBakedGeometry.BakedFace>();
        for (int axis = 0; axis < 3; axis++) for (int sign : new int[] {-1, 1}) {
            var vertices = new ArrayList<YsmBakedGeometry.Vertex>();
            for (int[] corner : new int[][] {{-1,-1}, {1,-1}, {1,1}, {-1,1}}) {
                double[] point = new double[3];
                point[axis] = sign * half[axis];
                point[(axis + 1) % 3] = corner[0] * half[(axis + 1) % 3];
                point[(axis + 2) % 3] = corner[1] * half[(axis + 2) % 3];
                vertices.add(new YsmBakedGeometry.Vertex(new Vector(point[0], point[1], point[2]),
                        (corner[0] > 0 ? 9 : 3) / 128.0, (corner[1] > 0 ? 16 : 7) / 64.0));
            }
            faces.add(new YsmBakedGeometry.BakedFace(
                    new Vector(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0), vertices));
        }
        var reconstructed = YsmBakedGeometry.reconstructReference(faces, 128, 64);
        var size = reconstructed.size();
        var unsigned = java.util.stream.DoubleStream.of(size.x(), size.y(), size.z()).map(Math::abs).sorted().toArray();
        check(java.util.Arrays.equals(unsigned, new double[]{4, 6, 10}), "baked native block-to-pixel dimensions");
        check(reconstructed.faces().stream().allMatch(face ->
                face.visible() && Math.abs(face.width()) == 6 && Math.abs(face.height()) == 9),
                "baked per-face UV dimensions");
        rejects(() -> YsmBakedGeometry.reconstructReference(List.of(), 128, 64));
        rejects(() -> YsmBakedGeometry.reconstructReference(faces, 0, 64));
    }
    private static Group bone(String name, List<Cube> cubes, List<Group> children) {
        return new Group(name, Vector.ZERO, Vector.ZERO, Vector.ONE, true, cubes, children, null, "{}");
    }
    private static Group root(String part, List<Group> children) {
        return new Group(part, Vector.ZERO, Vector.ZERO, Vector.ONE, true, List.of(), children,
                new Root(DIGEST, part, 64, 64, "{}"), "{}");
    }
    private static void rejects(Runnable operation) {
        try { operation.run(); }
        catch (IllegalArgumentException | UnsupportedOperationException expected) { return; }
        throw new AssertionError("Invalid geometry was accepted");
    }
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
