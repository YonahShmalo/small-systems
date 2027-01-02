# ckpt

A checkpoint is a list of chunk hashes: an unchanged tensor costs no bytes, and one root hash proves the restore.

    go run ckpt.go

Needs Go 1.25+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): After a full 256 MiB save, a fine-tune that changes 2 of 64 layers writes 8.0 MiB (3.1%); both checkpoints restore bit for bit and one flipped bit is caught.

```
main.Mem: full save 256 MiB at 2404 MiB/s; fine-tune save wrote 8.0 MiB (3.1%); both restore bit for bit at 850 MiB/s
one bit flipped in one stored chunk: chunk 6717365691f9 is corrupt
main.Dir: full save 256 MiB at 1824 MiB/s; fine-tune save wrote 8.0 MiB (3.1%); both restore bit for bit at 867 MiB/s
this binary: 2.3 MB, no dependencies
```

**Why a lab cares:** Fine-tunes and sweeps share most of their bytes with a base model.

**Teaches (Go):** interfaces (`Store` with an in-memory and a directory implementation), a worker pool over channels, `errors.Join`, a single static binary.

**How it works**

- Each tensor is cut into 1 MiB chunks, and each chunk is stored under its SHA-256.
- The manifest (names, sizes, chunk hashes) is stored as one more chunk. Its hash is the checkpoint's name.
- Workers only hash. One goroutine owns the store, so the store needs no lock.
- `Restore` hashes every chunk again on the way back, so corruption cannot pass silently.

**Notes**

- Saving runs at 2,404 MiB/s into memory and 1,824 MiB/s into a directory; the binary is 2.3 MB.

## Iteration 2: prove one layer with six hashes

The root becomes the top of a hash tree over the manifest's entries. An entry plus its sibling hashes on the way up ties it to the root, so one tensor can be fetched and verified without the rest of the checkpoint.

**Result** (same machine, 2027-01-02): One layer of 64 is fetched and proven against the root with 6 hashes (192 bytes); the proof is rejected against the other checkpoint and with one bit changed.

```
one layer of 64 fetched and proven against the root with 6 hashes (192 bytes); the proof fails against the other checkpoint, and with one bit changed
```

**Teaches:** named results, closures over errors, `slices.IndexFunc`, byte-level hashing.

**How it works**

- `tree` folds the entry hashes pairwise into a root and collects one leaf's siblings. An odd one out moves up unchanged.
- `Fetch` climbs from the entry to the root using the proof, refuses on a mismatch, then reads the tensor with the same per-chunk check as `Restore`.
- Leaves and inner nodes are hashed with different prefixes so one cannot pass for the other.

**Notes**

- The root's definition changed, so iteration 1 checkpoints are not readable by iteration 2.
- This iteration is over the first budget of 250 lines; its budget is 300.

**Lines:** 283 of a budget of 300 (iteration 1 was 194 of 250). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
