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
	root = sha256.Sum256(m.Bytes())
	put(root, m.Bytes())
	return
}

// Every chunk is hashed again on the way back: a flipped bit anywhere cannot pass.
func Restore(root Hash, s Store) ([]Tensor, error) {
	get := func(h Hash) ([]byte, error) {
		b, err := s.Get(h)
		if err == nil && sha256.Sum256(b) != h {
			err = fmt.Errorf("chunk %x is corrupt", h[:6])
		}
		return b, err
	}
	m, err := get(root)
	if err != nil {
		return nil, err
	}
	var es []Entry
	gob.NewDecoder(bytes.NewReader(m)).Decode(&es)
	ts := make([]Tensor, len(es))
	for i, e := range es {
		ts[i] = Tensor{e.Name, make([]byte, 0, e.Size)}
		for _, h := range e.Chunks {
			b, err := get(h)
			if err != nil {
				return nil, err
			}
			ts[i].Data = append(ts[i].Data, b...)
		}
	}
	return ts, nil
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
			var es []Entry
			gob.NewDecoder(bytes.NewReader(m[root])).Decode(&es)
			h := es[5].Chunks[2]
			m[h] = bytes.Clone(m[h])
			m[h][12345] ^= 1
			_, err := Restore(root, s)
			check(err != nil, "corruption went unnoticed")
			fmt.Println("one bit flipped in one stored chunk:", err)
		}
	}
	exe, _ := os.Executable()
	if st, err := os.Stat(exe); err == nil {
		fmt.Printf("this binary: %.1f MB, no dependencies\n", float64(st.Size())/1e6)
	}
}
