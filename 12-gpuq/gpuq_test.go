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
func simulate(t *testing.T, p Policy, load float64, urgent bool) (util float64, wait []time.Duration, js []*Job) {
	synctest.Test(t, func(t *testing.T) {
		var submit, t0 = make(chan *Job), time.Now()
		js = trace(5000, load)
		for _, j := range js {
			j.Urgent = urgent && j.ID%20 == 0 && j.GPUs <= 8
		}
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
			if !urgent && !j.Promise.IsZero() && j.Start.After(j.Promise) {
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
			if !urgent && used > gpus {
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
			u, w, _ := simulate(t, p, load, false)
			var mean time.Duration
			for _, x := range w {
				mean += x / time.Duration(len(w))
			}
			t.Logf("offered load %.1f %-10T %4.1f%% of GPU-hours used, wait mean %v, p50 %v, p99 %v", load, p, 100*u,
				mean.Round(time.Minute), w[len(w)/2].Round(time.Second), w[len(w)*99/100].Round(time.Minute))
		}
	}
}

// Iteration 2: one job in twenty is urgent. Priority alone puts it at the head of the queue;
// preemption also clears room for it, at the cost of the victims' work since their last checkpoint.
func TestUrgent(t *testing.T) {
	for _, p := range []Policy{Backfill{}, Urgent{Every: time.Hour}, Urgent{Every: 10 * time.Minute}, Urgent{Every: time.Minute}} {
		u, _, js := simulate(t, p, 0.9, true)
		var w []time.Duration
		var lost, work, other time.Duration
		for _, j := range js {
			lost, work = lost+time.Duration(j.GPUs)*j.Lost, work+time.Duration(j.GPUs)*j.Dur
			if j.Urgent {
				w = append(w, j.End.Add(-j.Dur).Sub(j.Queued))
			} else {
				other += j.End.Sub(j.Queued) / 4750
			}
		}
		slices.Sort(w)
		name := "priority only"
		if p, ok := p.(Urgent); ok {
			name = "preempt, checkpoint every " + p.Every.String()
		}
		t.Logf("%-36s urgent wait p50 %v, p99 %v; %.1f%% of GPU-hours redone; others finish in %v on average; %.1f%% used",
			name, w[len(w)/2].Round(time.Second), w[len(w)*99/100].Round(time.Minute), 100*float64(lost)/float64(work), other.Round(time.Minute), 100*u)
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
