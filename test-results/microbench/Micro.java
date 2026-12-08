import org.automerge.*;
import java.util.Optional;

/** Where does per-op sync time go, and does it grow with history? Two writers, interleaved like the app. */
public class Micro {
    static long tCommit, tGen, tRecv, tApply, tEnc;
    static int BATCH = System.getenv("BATCH") == null ? 1 : Integer.parseInt(System.getenv("BATCH")); static int seq = 0; static boolean NOSEQ = System.getenv("NOSEQ") != null;

    static void op(Document d, String id) {
        long t = System.nanoTime();
        try (Transaction tx = d.startTransaction()) {
            tx.set(ObjectId.ROOT, id + "/asset/" + (seq % 100), Math.random() + "," + Math.random());
            if (!NOSEQ) tx.set(ObjectId.ROOT, id + "/seq", seq); seq++;
            tx.commit();
        }
        tCommit += System.nanoTime() - t;
    }

    // deliver everything both ways until quiet, timing generate vs receive
    static void pump(Document a, SyncState sa, Document b, SyncState sb) {
        while (true) {
            long t = System.nanoTime();
            Optional<byte[]> m1 = a.generateSyncMessage(sa);
            tGen += System.nanoTime() - t;
            if (m1.isPresent()) { t = System.nanoTime(); b.receiveSyncMessage(sb, m1.get()); tRecv += System.nanoTime() - t; }
            t = System.nanoTime();
            Optional<byte[]> m2 = b.generateSyncMessage(sb);
            tGen += System.nanoTime() - t;
            if (m2.isPresent()) { t = System.nanoTime(); a.receiveSyncMessage(sa, m2.get()); tRecv += System.nanoTime() - t; }
            if (m1.isEmpty() && m2.isEmpty()) return;
        }
    }

    public static void main(String[] args) {
        String mode = args[0]; // "sync" = sync protocol per op, "changes" = encodeChangesSince/applyEncodedChanges per op
        int total = Integer.parseInt(args[1]), every = Integer.parseInt(args[2]);
        Document h = new Document(), j = new Document();
        SyncState sh = new SyncState(), sj = new SyncState();
        pump(h, sh, j, sj);
        System.out.println(mode + ": ops-per-node, us/op: commit, generate, receive, encode, apply (avg over last " + every + " ticks)");
        for (int i = 1; i <= total; i++) {
            if (mode.equals("sync")) {
                op(h, "host"); op(j, "join");
                if (i % BATCH == 0) pump(h, sh, j, sj);
            } else {
                ChangeHash[] hh = h.getHeads(), jh = j.getHeads();
                op(h, "host"); op(j, "join");
                long t = System.nanoTime();
                byte[] fromH = h.encodeChangesSince(hh), fromJ = j.encodeChangesSince(jh);
                tEnc += System.nanoTime() - t;
                t = System.nanoTime();
                j.applyEncodedChanges(fromH); h.applyEncodedChanges(fromJ);
                tApply += System.nanoTime() - t;
            }
            if (i % every == 0) {
                double n = 2.0 * every * 1000; // ops in interval, ns->us
                System.out.printf("%d, %.0f, %.0f, %.0f, %.0f, %.0f%n", i, tCommit / n, tGen / n, tRecv / n, tEnc / n, tApply / n);
                tCommit = tGen = tRecv = tEnc = tApply = 0;
            }
        }
    }
}
