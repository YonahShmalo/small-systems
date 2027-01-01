package gpuq

import (
	"context"
	"math"
	"math/rand/v2"
	"slices"
	"testing"
	"testing/synctest"
	"time"
)

const gpus = 64

// Heavy-tailed on both axes: most jobs want 1 or 2 GPUs for minutes, a few want 32 or 64 for hours.
func trace(n int, load float64) []*Job {
	r := rand.New(rand.NewPCG(1, 2))
	js := make([]*Job, n)
	var work, t float64
	for i := range js {
		g := 1 << min(6, int(-math.Log2(1-r.Float64())))
		d := min(24*3600, 300/math.Pow(1-r.Float64(), 1/1.5))
		js[i] = &Job{ID: i, GPUs: g, Dur: time.Duration(d * float64(time.Second))}
		work += float64(g) * d
	}
	for _, j := range js { // Poisson arrivals at the rate that keeps the cluster `load` busy
		t += r.ExpFloat64() * work / float64(n) / gpus / load
		j.Arrive = time.Duration(t * float64(time.Second))
	}
	return js
}

// Inside the bubble the clock is fake: it jumps ahead whenever every goroutine is blocked, so
// weeks of cluster time run in milliseconds and the same trace gives the same answer every time.
func simulate(t *testing.T, p Policy, load float64) (util float64, wait []time.Duration) {
	synctest.Test(t, func(t *testing.T) {
		js, submit, t0 := trace(5000, load), make(chan *Job), time.Now()
		go func() {
			for _, j := range js {
				time.Sleep(time.Until(t0.Add(j.Arrive)))
				submit <- j
			}
			close(submit)
		}()
		done := Run(context.Background(), gpus, p, submit)
		if len(done) != len(js) {
			t.Fatal("jobs lost")
		}
		var work time.Duration
		for _, j := range js {
			work += time.Duration(j.GPUs) * j.Dur
			wait = append(wait, j.Start.Sub(j.Queued))
			if !j.Promise.IsZero() && j.Start.After(j.Promise) {
				t.Errorf("job %d was promised %v and started %v", j.ID, j.Promise.Sub(t0), j.Start.Sub(t0))
			}
		}
		slices.SortFunc(done, func(a, b *Job) int { return a.Start.Compare(b.Start) }) // never more than 64 GPUs in use
		for i, j := range done {
			used := 0
			for _, k := range done[:i+1] {
				if k.End.After(j.Start) {
					used += k.GPUs
				}
			}
			if used > gpus {
				t.Fatalf("%d GPUs in use at %v", used, j.Start.Sub(t0))
			}
		}
		util = float64(work) / float64(time.Since(t0)) / gpus
		slices.Sort(wait)
	})
	return
}

func TestQueue(t *testing.T) {
	for _, load := range []float64{0.7, 0.9} {
		for _, p := range []Policy{FIFO{}, Backfill{}} {
			u, w := simulate(t, p, load)
			var mean time.Duration
			for _, x := range w {
				mean += x / time.Duration(len(w))
			}
			t.Logf("offered load %.1f %-10T %4.1f%% of GPU-hours used, wait mean %v, p50 %v, p99 %v", load, p, 100*u,
				mean.Round(time.Minute), w[len(w)/2].Round(time.Second), w[len(w)*99/100].Round(time.Minute))
		}
	}
}

func TestCancel(t *testing.T) { // cancelling stops the scheduler and every job goroutine: the bubble fails on a leak
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithTimeout(context.Background(), time.Hour)
		defer cancel()
		submit := make(chan *Job, 1)
		submit <- &Job{GPUs: 8, Dur: 100 * time.Hour}
		if done := Run(ctx, gpus, FIFO{}, submit); len(done) != 0 {
			t.Fatal("job should not have finished")
		}
	})
}
