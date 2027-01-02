package main

import (
	"fmt"
	"slices"
	"sync"
	"time"
)

type stat struct{ bytes, msgs int }

// Rank i of p. The vector is cut into p chunks. In step s of the first pass rank i sends chunk i-s
// to its right neighbour and adds what arrives from the left into chunk i-s-1; after p-1 steps it
// holds the finished sum of chunk i+1. The second pass sends the finished chunks round the same way.
// Every rank sends p-1 chunks per pass: 2(p-1)/p of the vector, whatever p is.
func rank(i, p int, x []float32, in <-chan []float32, out chan<- []float32, sent *stat, inner func([]float32)) {
	chunk := func(k int) []float32 {
		k = (k%p + p) % p
		return x[k*len(x)/p : (k+1)*len(x)/p]
	}
	send := func(c []float32) {
		out <- slices.Clone(c) // a message is a copy: the bytes leave this rank
		sent.bytes += 4 * len(c)
		sent.msgs++
	}
	for s := 0; s < p-1; s++ {
		send(chunk(i - s))
		for j, v := range <-in {
			chunk(i - s - 1)[j] += v
		}
	}
	inner(chunk(i + 1)) // iteration 2: the chunk this rank now owns; a plain ring does nothing here
	for s := 0; s < p-1; s++ {
		send(chunk(i + 1 - s))
		copy(chunk(i-s), <-in)
	}
}

// Links hold one message. With unbuffered links every rank would block in its first send,
// waiting for a neighbour that is also sending, and the ring would deadlock.
func ring(xs [][]float32) []stat {
	p := len(xs)
	sent, links := make([]stat, p), make([]chan []float32, p)
	for i := range links {
		links[i] = make(chan []float32, 1)
	}
	var wg sync.WaitGroup
	for i := range p {
		wg.Go(func() { rank(i, p, xs[i], links[(i+p-1)%p], links[i], &sent[i], func([]float32) {}) })
	}
	wg.Wait()
	return sent
}

// Iteration 2: fold the ring. Lay the ranks out as a grid with a ring along every dimension. A rank
// runs the first pass along dimension 0, finishes the chunk it then owns across the remaining
// dimensions (this same function, one level down), and runs the second pass along dimension 0.
// The bytes telescope to the same 2(p-1)/p whatever the grid; the messages per rank fall from
// 2(p-1) to the sum of 2(side-1).
func grid(xs [][]float32, dims []int) []stat {
	sent, links := make([]stat, len(xs)), make([][]chan []float32, len(dims))
	for d := range links {
		links[d] = make([]chan []float32, len(xs))
		for i := range links[d] {
			links[d][i] = make(chan []float32, 1)
		}
	}
	var run func(i int, x []float32, d, stride int)
	run = func(i int, x []float32, d, stride int) {
		if d == len(dims) {
			return
		}
		c := i / stride % dims[d] // this rank's coordinate along d; its left neighbour differs only there
		left := i + ((c+dims[d]-1)%dims[d]-c)*stride
		rank(c, dims[d], x, links[d][left], links[d][i], &sent[i], func(y []float32) { run(i, y, d+1, stride*dims[d]) })
	}
	var wg sync.WaitGroup
	for i := range xs {
		wg.Go(func() { run(i, xs[i], 0, 1) })
	}
	wg.Wait()
	return sent
}

// The obvious way: everyone sends the whole vector to rank 0, which sums and sends it back.
func star(xs [][]float32) []stat {
	p, n := len(xs), len(xs[0])
	sent, up, down := make([]stat, p), make(chan []float32), make([]chan []float32, p)
	var wg sync.WaitGroup
	for i := 1; i < p; i++ {
		down[i] = make(chan []float32)
		wg.Go(func() {
			up <- slices.Clone(xs[i])
			sent[i].bytes = 4 * n
			copy(xs[i], <-down[i])
		})
	}
	for range p - 1 {
		for j, v := range <-up {
			xs[0][j] += v
		}
	}
	for i := 1; i < p; i++ {
		down[i] <- slices.Clone(xs[0])
		sent[0].bytes += 4 * n
	}
	wg.Wait()
	return sent
}

func data(p, n int) ([][]float32, []float32) { // small integers, so float sums are exact in any order
	xs, sum := make([][]float32, p), make([]float32, n)
	for i := range xs {
		xs[i] = make([]float32, n)
		for j := range xs[i] {
			xs[i][j] = float32((i*31 + j*17) % 100)
			sum[j] += xs[i][j]
		}
	}
	return xs, sum
}

func main() {
	for _, p := range []int{1, 2, 3, 5, 8, 16} {
		for _, n := range []int{p * 1000, p*1000 + 7, 17} {
			xs, sum := data(p, max(n, p))
			sent := ring(xs)
			for i := range xs {
				if !slices.Equal(xs[i], sum) {
					panic(fmt.Sprint("wrong sum ", p, n, i))
				}
				if n == p*1000 && sent[i].bytes != 2*(p-1)*4*n/p {
					panic(fmt.Sprint("wrong byte count ", p, n, i))
				}
			}
		}
	}
	fmt.Println("ring: every rank ends with the exact sum for p = 1..16; bytes sent per rank = 2(p-1)/p x vector, to the byte")

	const p, n = 8, 8_000_000
	for _, f := range []struct {
		name string
		run  func([][]float32) []stat
	}{{"ring", ring}, {"star", star}} {
		xs, sum := data(p, n)
		t0 := time.Now()
		sent := f.run(xs)
		dt := time.Since(t0)
		if !slices.Equal(xs[p-1], sum) {
			panic("wrong sum")
		}
		total, most := 0, 0
		for _, b := range sent {
			total, most = total+b.bytes, max(most, b.bytes)
		}
		fmt.Printf("%s, %d ranks x %d MiB: busiest rank sends %d MiB (%.2fx the mean), %v\n",
			f.name, p, 4*n>>20, most>>20, float64(most*p)/float64(total), dt.Round(time.Millisecond))
	}

	for _, dims := range [][]int{{64}, {8, 8}, {4, 4, 4}, {2, 2, 2, 2, 2, 2}} {
		for _, n := range []int{64_000, 64_007} {
			xs, sum := data(64, n)
			sent := grid(xs, dims)
			msgs := 0
			for _, side := range dims {
				msgs += 2 * (side - 1)
			}
			for i := range xs {
				if !slices.Equal(xs[i], sum) || sent[i].msgs != msgs || (n == 64_000 && sent[i].bytes != 2*63*4*n/64) {
					panic(fmt.Sprint("grid ", dims, n, i, sent[i]))
				}
			}
			if n == 64_000 {
				fmt.Printf("64 ranks as %v: exact sum, every rank sends %d bytes of a %d-byte vector in %d messages\n", dims, sent[0].bytes, 4*n, msgs)
			}
		}
	}
}
