import java.util.Properties;

/** Standalone contract checks against the same client jar as the GL replay. */
public final class DenseCityReplayTest {
    private static DenseCityReplay.Schedule parse(String... entries) {
        var options=new Properties();
        for (String entry:entries) {
            String[] pair=entry.split("=",2);
            options.setProperty(pair[0],pair[1]);
        }
        return DenseCityReplay.Schedule.parse(options);
    }

    private static void invalid(String... entries) {
        try {
            parse(entries);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(String.join(" ",entries));
    }

    private static void missed(DenseCityReplay.Schedule route,int frame,int action,boolean pending) {
        try {
            route.start(frame,action,pending);
        } catch (AssertionError expected) {
            return;
        }
        throw new AssertionError("Accepted missed deadline at "+frame);
    }

    public static void main(String[] args) {
        if (parse()!=null || parse("seconds=60","record=true")!=null) throw new AssertionError("Timed mode");
        invalid("reference=true");
        for (String value:new String[]{"","-1","+2","0","099","1.2"," 100","33","1000001","4294967296"})
            invalid("frames="+value);
        for (String option:new String[]{"seconds=120","interactive=true","record=true","reference=yes",
                "actions=2","actions=31","actions=3.0"}) invalid("frames=100",option);

        var route=parse("frames=100","actions=3","reference=true");
        if (!route.reference() || !route.start(0,0,false) || route.start(9,0,true)
                || route.start(9,1,false) || !route.start(10,1,false) || !route.start(20,2,false)
                || route.start(33,2,true) || route.start(34,3,false)) throw new AssertionError("Edit schedule");
        missed(route,10,0,true);
        missed(route,11,1,false);
        missed(route,20,1,true);
        missed(route,34,2,true);
        if (parse("frames=34").index(4)!=8) throw new AssertionError("Fractional deadline");
    }
}
