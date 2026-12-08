// Same workload as Micro.java on Automerge JS (wasm): two writers, each op shipped as raw changes.
import * as A from "@automerge/automerge";
const [total, every, noseq] = [Number(process.argv[2]), Number(process.argv[3]), process.argv[4] === "noseq"];
let h = A.init(), j = A.init(), seq = 0, tC = 0n, tA = 0n;
const op = (d, id) => {
  const t = process.hrtime.bigint();
  const n = A.change(d, x => { x[`${id}/asset/${seq % 100}`] = `${Math.random()},${Math.random()}`; if (!noseq) x[`${id}/seq`] = seq; seq++; });
  tC += process.hrtime.bigint() - t;
  return n;
};
console.log(`js ${noseq ? "noseq" : "seq"}: ops-per-node, us/op: commit, apply`);
for (let i = 1; i <= total; i++) {
  const hh = A.getHeads(h), jh = A.getHeads(j);
  h = op(h, "host"); j = op(j, "join");
  const fromH = A.getChangesSince ? A.getChangesSince(h, hh) : A.getChanges(A.view(h, hh), h);
  const fromJ = A.getChangesSince ? A.getChangesSince(j, jh) : A.getChanges(A.view(j, jh), j);
  const t = process.hrtime.bigint();
  [j] = A.applyChanges(j, fromH); [h] = A.applyChanges(h, fromJ);
  tA += process.hrtime.bigint() - t;
  if (i % every === 0) { const n = 2 * every * 1000; console.log(`${i}, ${Number(tC) / n | 0}, ${Number(tA) / n | 0}`); tC = tA = 0n; }
}
