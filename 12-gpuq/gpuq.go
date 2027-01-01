// Package gpuq is a gang scheduler for a GPU cluster: a job needs all of its GPUs at once.
package gpuq

import (
	"context"
	"slices"
	"time"
)

type Job struct {
	ID, GPUs                    int
	Arrive, Dur                 time.Duration
	Queued, Start, End, Promise time.Time
}

// A Policy names the next queued job to start now, or nil to wait. run is sorted by End.
type Policy interface {
	Next(now time.Time, free int, queue, run []*Job) *Job
}

type FIFO struct{}

func (FIFO) Next(_ time.Time, free int, q, _ []*Job) *Job {
	if len(q) > 0 && q[0].GPUs <= free {
		return q[0]
	}
	return nil
}

// Backfill keeps FIFO's promise to the head of the queue and gives away only what the promise
// does not need. If the head does not fit, it is promised the moment enough running jobs will
// have ended. A later job may start now if it ends by then, or fits in the GPUs left over then.
type Backfill struct{}

func (Backfill) Next(now time.Time, free int, q, run []*Job) *Job {
	if len(q) == 0 || q[0].GPUs <= free {
		return FIFO{}.Next(now, free, q, run)
	}
	head, avail := q[0], free
	var shadow time.Time
	for _, r := range run {
		if avail += r.GPUs; avail >= head.GPUs {
			shadow = r.End
			break
		}
	}
	if head.Promise.IsZero() {
		head.Promise = shadow
	}
	for _, j := range q[1:] {
		if j.GPUs <= free && (!now.Add(j.Dur).After(shadow) || j.GPUs <= avail-head.GPUs) {
			return j
		}
	}
	return nil
}

// Run is the only goroutine that touches the queue and the GPU count. Submissions and
// completions reach it as messages; each running job is a goroutine that holds its GPUs for Dur.
func Run(ctx context.Context, gpus int, p Policy, submit <-chan *Job) (finished []*Job) {
	var queue, run []*Job
	free, done := gpus, make(chan *Job)
	for submit != nil || len(queue)+len(run) > 0 {
		select {
		case j, ok := <-submit:
			if !ok {
				submit = nil // a nil channel never fires: this case is now off
				continue
			}
			j.Queued = time.Now()
			queue = append(queue, j)
		case j := <-done:
			free += j.GPUs
			run = slices.DeleteFunc(run, func(r *Job) bool { return r == j })
			finished = append(finished, j)
		case <-ctx.Done():
			return
		}
		for j := p.Next(time.Now(), free, queue, run); j != nil; j = p.Next(time.Now(), free, queue, run) {
			free -= j.GPUs
			j.Start, j.End = time.Now(), time.Now().Add(j.Dur)
			queue = slices.DeleteFunc(queue, func(q *Job) bool { return q == j })
			run = append(run, j)
			slices.SortFunc(run, func(a, b *Job) int { return a.End.Compare(b.End) })
			go func() {
				select {
				case <-time.After(j.Dur):
					done <- j
				case <-ctx.Done():
				}
			}()
		}
	}
	return
}
