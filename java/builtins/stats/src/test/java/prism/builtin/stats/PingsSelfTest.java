package prism.builtin.stats;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import prism.api.source.Reply;
import prism.api.source.Source;

/** Checks how the Ping column asks for players and shows them. Run by `gradle check`. */
public final class PingsSelfTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        List<String> bodies = new ArrayList<>();
        List<CompletableFuture<Reply>> asks = new ArrayList<>();
        boolean[] on = {true};
        Source source = (Source) Proxy.newProxyInstance(PingsSelfTest.class.getClassLoader(), new Class<?>[] {Source.class}, (p, m, a) -> {
            if (m.getName().equals("usable")) return on[0];
            check(m.getName().equals("post") && a[0].equals("/prism/pings"), "only posts to /prism/pings: " + m.getName());
            bodies.add((String) a[1]);
            asks.add(new CompletableFuture<>());
            return asks.get(asks.size() - 1);
        });
        UUID a = new UUID(0x4000, 1), b = new UUID(0x4000, 2), c = new UUID(0x4000, 3);
        long[] time = {1_000_000};
        Pings pings = new Pings(source, () -> time[0]);
        check(pings.of(a) == null && pings.of(b) == null && pings.of(c) == null, "not known at first");
        pings.flush();
        check(bodies.isEmpty(), "waits while tab fills");
        time[0] += Pings.SETTLE_MS;
        pings.flush();
        check(bodies.size() == 1 && bodies.get(0).split("\",\"").length == 3, "everyone in one request: " + bodies);
        check(pings.of(a) == null, "still waiting");
        time[0] += Pings.GAP_MS;
        pings.flush();
        check(bodies.size() == 1, "nobody asked for while their answer is coming");
        asks.get(0).complete(reply("{\"pings\":{\"" + plain(a) + "\":87,\"" + plain(b) + "\":null}}"));
        check(Integer.valueOf(87).equals(pings.of(a)), "a's ping");
        check(Integer.valueOf(Pings.NONE).equals(pings.of(b)), "none for b");
        check(Integer.valueOf(Pings.NONE).equals(pings.of(c)), "c wasn't answered: a dash until asked again");
        pings.flush();
        check(bodies.size() == 1, "nobody asked twice");

        UUID late = new UUID(0x4000, 9);
        pings.of(late);
        time[0] += Pings.SETTLE_MS;
        pings.flush();
        check(bodies.size() == 2, "a late joiner, once the gap is over");
        asks.get(1).complete(reply("{\"pings\":{\"" + plain(late) + "\":5}}"));
        pings.of(new UUID(0x4000, 10));
        time[0] += Pings.SETTLE_MS;
        pings.flush();
        check(bodies.size() == 2, "not two requests within the gap");
        time[0] += Pings.GAP_MS;
        pings.flush();
        check(bodies.size() == 3, "after the gap");
        asks.get(2).complete(null);   // failed
        time[0] += 6 * 60_000;
        check(pings.of(c) == null && pings.of(new UUID(0x4000, 10)) == null, "failures asked again after 5 minutes");
        time[0] += Pings.SETTLE_MS;

        on[0] = false;
        check(Integer.valueOf(Pings.NONE).equals(pings.of(new UUID(0x4000, 4))), "source off: a dash, not waiting forever");
        check(bodies.size() == 3, "nothing asked while off");

        check(Pings.cell(null, true).equals("§8…") && Pings.cell(0, true).equals("§8-"), "waiting and none");
        check(Pings.cell(42, true).equals("§a42") && Pings.cell(300, true).equals("§c300") && Pings.cell(42, false).equals("§742"), "colours");
        for (List<Columns.Col> cols : java.util.Arrays.asList(Columns.bedwars(), Columns.duels(), Columns.skywars()))
            check(Columns.find(cols, "Ping") != null && Columns.find(cols, "Ping").ping, "every game has the column");
        check(Columns.options(Columns.bedwars()).stream().anyMatch(o -> o.label().equals("Ping") && o.samples().get(0).equals("§a42") && o.warning().isEmpty()), "sample cells");

        if (failed > 0) {
            System.out.println("pings: " + failed + " check(s) failed");
            System.exit(1);
        }
        System.out.println("pings: all checks passed");
    }

    private static String plain(UUID id) { return id.toString().replace("-", ""); }

    private static void check(boolean ok, String what) {
        if (ok) return;
        failed++;
        System.out.println("FAIL: " + what);
    }

    private static Reply reply(String body) {
        return new Reply() {
            @Override public int status() { return 200; }
            @Override public String body() { return body; }
            @Override public String header(String name) { return null; }
            @Override public String error() { return ""; }
        };
    }
}
