package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/gob"
	"encoding/hex"
	"errors"
	"fmt"
	"math/rand/v2"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"sync"
	"time"
)

type Hash = [32]byte

const Chunk = 1 << 20

type Tensor struct {
	Name string
	Data []byte
}

// A checkpoint is this list, stored as one more chunk. Its hash names the whole checkpoint.
type Entry struct {
	Name   string
	Size   int
	Chunks []Hash
}

// Chunks are stored under their own hash, so a chunk that did not change is already there.
type Store interface {
	Put(h Hash, b []byte) (isNew bool, err error)
	Get(h Hash) ([]byte, error)
}

type Mem map[Hash][]byte

func (m Mem) Put(h Hash, b []byte) (bool, error) {
	_, ok := m[h]
	m[h] = b
	return !ok, nil
}
func (m Mem) Get(h Hash) ([]byte, error) { return m[h], nil }

type Dir string

func (d Dir) path(h Hash) string { return filepath.Join(string(d), hex.EncodeToString(h[:])) }
func (d Dir) Put(h Hash, b []byte) (bool, error) {
	if _, err := os.Stat(d.path(h)); err == nil {
		return false, nil
	}
	return true, os.WriteFile(d.path(h), b, 0o644)
}
func (d Dir) Get(h Hash) ([]byte, error) { return os.ReadFile(d.path(h)) }

// Workers only hash; this goroutine alone touches the store, so the store needs no lock.
func Save(ts []Tensor, s Store) (root Hash, written int, err error) {
	type job struct {
		t, c int
		b    []byte
		h    Hash
	}
	es := make([]Entry, len(ts))
	jobs, done := make(chan job), make(chan job)
	var wg sync.WaitGroup
	for range runtime.NumCPU() {
		wg.Go(func() {
			for j := range jobs {
				j.h = sha256.Sum256(j.b)
				done <- j
			}
		})
	}
	go func() {
		for t, x := range ts {
			es[t] = Entry{x.Name, len(x.Data), make([]Hash, (len(x.Data)+Chunk-1)/Chunk)}
			for c := range es[t].Chunks {
				jobs <- job{t: t, c: c, b: x.Data[c*Chunk : min((c+1)*Chunk, len(x.Data))]}
			}
		}
		close(jobs)
		wg.Wait()
		close(done)
	}()
	put := func(h Hash, b []byte) {
		isNew, e := s.Put(h, b)
		if isNew {
			written += len(b)
		}
		err = errors.Join(err, e)
	}
	for j := range done {
		es[j.t].Chunks[j.c] = j.h
		put(j.h, j.b)
	}
	var m bytes.Buffer
	gob.NewEncoder(&m).Encode(es)
	root, _ = tree(leaves(es), 0)
	put(root, m.Bytes())
	return
}

// Every chunk is hashed again on the way back: a flipped bit anywhere cannot pass.
func read(s Store, e Entry) ([]byte, error) {
	data := make([]byte, 0, e.Size)
	for _, h := range e.Chunks {
		b, err := s.Get(h)
		if err == nil && sha256.Sum256(b) != h {
			err = fmt.Errorf("chunk %x is corrupt", h[:6])
		}
		if err != nil {
			return nil, err
		}
		data = append(data, b...)
	}
	return data, nil
}

func manifest(root Hash, s Store) (es []Entry, err error) {
	m, err := s.Get(root)
	if err == nil {
		err = gob.NewDecoder(bytes.NewReader(m)).Decode(&es)
	}
	if r, _ := tree(leaves(es), 0); err == nil && r != root {
		err = errors.New("manifest does not match its root")
	}
	return
}

func Restore(root Hash, s Store) ([]Tensor, error) {
	es, err := manifest(root, s)
	ts := make([]Tensor, len(es))
	for i, e := range es {
		if ts[i].Name = e.Name; err == nil {
			ts[i].Data, err = read(s, e)
		}
	}
	return ts, err
}

// Iteration 2: prove one layer with a handful of hashes. The root is no longer the hash of the
// whole list but the top of a hash tree over its entries, so an entry plus its sibling hashes on
// the way up is enough to tie it to the root. Whoever trusts the root can fetch one tensor and
// check it without seeing the rest of the checkpoint.
type Proof struct {
	E    Entry
	I, N int // which leaf, of how many
	Path []Hash
}

func node(l, r Hash) Hash { return sha256.Sum256(append(append([]byte{1}, l[:]...), r[:]...)) }

func leaves(es []Entry) []Hash {
	hs := make([]Hash, len(es))
	for i, e := range es {
		b := bytes.NewBuffer([]byte{0}) // leaves and inner nodes are hashed differently, so neither can pose as the other
		gob.NewEncoder(b).Encode(e)
		hs[i] = sha256.Sum256(b.Bytes())
	}
	return hs
}

// tree folds a level into its root, collecting leaf i's siblings on the way. An odd one out moves up as it is.
func tree(level []Hash, i int) (root Hash, path []Hash) {
	for ; len(level) > 1; i /= 2 {
		if i^1 < len(level) {
			path = append(path, level[i^1])
		}
		next := make([]Hash, 0, (len(level)+1)/2)
		for j := 0; j+1 < len(level); j += 2 {
			next = append(next, node(level[j], level[j+1]))
		}
		if len(level)%2 == 1 {
			next = append(next, level[len(level)-1])
		}
		level = next
	}
	return level[0], path
}

func Prove(root Hash, name string, s Store) (Proof, error) {
	es, err := manifest(root, s)
	i := slices.IndexFunc(es, func(e Entry) bool { return e.Name == name })
	if err != nil || i < 0 {
		return Proof{}, errors.Join(err, errors.New("no such tensor"))
	}
	_, path := tree(leaves(es), i)
	return Proof{es[i], i, len(es), path}, nil
}

// Fetch climbs from the entry to the root, then reads the tensor, hashing each chunk as Restore does.
func Fetch(root Hash, p Proof, s Store) ([]byte, error) {
	h, path := leaves([]Entry{p.E})[0], p.Path
	for i, n := p.I, p.N; n > 1; i, n = i/2, (n+1)/2 {
		if i^1 >= n || len(path) == 0 {
			continue
		}
		if i%2 == 0 {
			h = node(h, path[0])
		} else {
			h = node(path[0], h)
		}
		path = path[1:]
	}
	if h != root {
		return nil, errors.New("proof does not lead to this root")
	}
	return read(s, p.E)
}

func check(cond bool, msg string) {
	if !cond {
		panic(msg)
	}
}

func main() {
	r := rand.NewChaCha8([32]byte{1})
	model := make([]Tensor, 64)
	for i := range model {
		model[i] = Tensor{fmt.Sprint("layer", i), make([]byte, 4<<20)}
		r.Read(model[i].Data)
	}
	dir, _ := os.MkdirTemp("", "ckpt")
	defer os.RemoveAll(dir)
	for _, s := range []Store{Mem{}, Dir(dir)} {
		t0 := time.Now()
		base, full, err := Save(model, s)
		check(err == nil, "save")
		mbps := float64(full>>20) / time.Since(t0).Seconds()

		tuned := append([]Tensor{}, model...) // a fine-tune: the last two layers change, the rest is frozen
		for _, i := range []int{62, 63} {
			tuned[i] = Tensor{model[i].Name, bytes.Clone(model[i].Data)}
			r.Read(tuned[i].Data)
		}
		root, delta, err := Save(tuned, s)
		check(err == nil && root != base, "save 2")

		t0 = time.Now()
		for _, c := range []struct {
			root Hash
			want []Tensor
		}{{base, model}, {root, tuned}} {
			got, err := Restore(c.root, s)
			check(err == nil && len(got) == 64, "restore")
			for i := range got {
				check(got[i].Name == c.want[i].Name && bytes.Equal(got[i].Data, c.want[i].Data), "restore differs")
			}
		}
		fmt.Printf("%T: full save %d MiB at %.0f MiB/s; fine-tune save wrote %.1f MiB (%.1f%%); both restore bit for bit at %.0f MiB/s\n",
			s, full>>20, mbps, float64(delta)/(1<<20), 100*float64(delta)/float64(full), float64(2*full>>20)/time.Since(t0).Seconds())

		if m, ok := s.(Mem); ok {
			p, err := Prove(root, "layer63", s)
			got, err2 := Fetch(root, p, s)
			check(err == nil && err2 == nil && bytes.Equal(got, tuned[63].Data), "fetch with proof")
			_, err = Fetch(base, p, s)
			check(err != nil, "a proof for one checkpoint passed for another")
			path := len(p.Path)
			p.Path[2][7] ^= 1 // one bit of the proof
			_, err = Fetch(root, p, s)
			check(err != nil, "a tampered proof passed")
			fmt.Printf("one layer of %d fetched and proven against the root with %d hashes (%d bytes); the proof fails against the other checkpoint, and with one bit changed\n", p.N, path, 32*path)
			es, _ := manifest(root, s)
			h := es[5].Chunks[2]
			m[h] = bytes.Clone(m[h])
			m[h][12345] ^= 1
			_, err = Restore(root, s)
			check(err != nil, "corruption went unnoticed")
			fmt.Println("one bit flipped in one stored chunk:", err)
		}
	}
	exe, _ := os.Executable()
	if st, err := os.Stat(exe); err == nil {
		fmt.Printf("this binary: %.1f MB, no dependencies\n", float64(st.Size())/1e6)
	}
}
