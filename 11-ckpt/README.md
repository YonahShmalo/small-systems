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

**Lines:** 194 of a budget of 250. A 40-second explainer is in [`short.mp4`](short.mp4).
