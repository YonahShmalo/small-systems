// Package gpuq is a gang scheduler for a GPU cluster: a job needs all of its GPUs at once.
package gpuq

import (
	"cmp"
	"context"
	"slices"
	"time"
)

type Job struct {
	ID, GPUs                    int
	Arrive, Dur                 time.Duration
	Queued, Start, End, Promise time.Time
	Urgent                      bool
	Saved, Lost                 time.Duration // iteration 2: work kept at the last checkpoint, work thrown away
	stop                        context.CancelFunc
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
		if j.GPUs <= free && (!now.Add(j.Dur-j.Saved).After(shadow) || j.GPUs <= avail-head.GPUs) {
			return j
		}
	}
	return nil
}

// Iteration 2: urgent jobs cut in, and checkpoints decide what that costs. Urgent is Backfill plus
// the right to stop running work when an urgent job at the head of the queue does not fit. A stopped
// job keeps what it had saved at its last checkpoint and loses the rest, so the victims are the
// running jobs with the fewest unsaved GPU-hours.
type Preemptor interface {
	Evict(now time.Time, free int, queue, run []*Job) []*Job
}

type Urgent struct {
	Backfill
	Every time.Duration // how often a job checkpoints
}

func (u Urgent) Evict(now time.Time, free int, q, run []*Job) (out []*Job) {
	unsaved := func(j *Job) time.Duration { return now.Sub(j.Start) % u.Every }
	vs := slices.DeleteFunc(slices.Clone(run), func(j *Job) bool { return j.Urgent })
	slices.SortFunc(vs, func(a, b *Job) int {
		return cmp.Compare(unsaved(a)*time.Duration(a.GPUs), unsaved(b)*time.Duration(b.GPUs))
	})
	for _, j := range vs {
		if len(q) == 0 || !q[0].Urgent || q[0].GPUs <= free {
			break
		}
		free += j.GPUs
		j.Saved, j.Lost = j.Saved+now.Sub(j.Start)-unsaved(j), j.Lost+unsaved(j)
		out = append(out, j)
	}
	return
}

// Run is the only goroutine that touches the queue and the GPU count. Submissions and
// completions reach it as messages; each running job is a goroutine that holds its GPUs until
// its remaining work is done or the scheduler cancels it.
func Run(ctx context.Context, gpus int, p Policy, submit <-chan *Job) (finished []*Job) {
	var queue, run []*Job
	free, done := gpus, make(chan *Job)
	enqueue := func(j *Job) { // urgent jobs first, otherwise in order of arrival
		queue = append(queue, j)
		slices.SortStableFunc(queue, func(a, b *Job) int { return cmp.Compare(btoi(b.Urgent), btoi(a.Urgent)) })
	}
	for submit != nil || len(queue)+len(run) > 0 {
		select {
		case j, ok := <-submit:
			if !ok {
				submit = nil // a nil channel never fires: this case is now off
				continue
			}
			j.Queued = time.Now()
			enqueue(j)
		case j := <-done:
			j.stop()
			free += j.GPUs
			run = slices.DeleteFunc(run, func(r *Job) bool { return r == j })
			finished = append(finished, j)
		case <-ctx.Done():
			return
		}
		if e, ok := p.(Preemptor); ok {
			for _, j := range e.Evict(time.Now(), free, queue, run) {
				j.stop() // its goroutine sees the cancelled context and lets go
				free += j.GPUs
				run = slices.DeleteFunc(run, func(r *Job) bool { return r == j })
				enqueue(j)
			}
		}
		for j := p.Next(time.Now(), free, queue, run); j != nil; j = p.Next(time.Now(), free, queue, run) {
			left := j.Dur - j.Saved
			free -= j.GPUs
			j.Start, j.End = time.Now(), time.Now().Add(left)
			queue = slices.DeleteFunc(queue, func(q *Job) bool { return q == j })
			run = append(run, j)
			slices.SortFunc(run, func(a, b *Job) int { return a.End.Compare(b.End) })
			jctx, stop := context.WithCancel(ctx)
			j.stop = stop
			go func() {
				select {
				case <-time.After(left):
					select {
					case done <- j:
					case <-jctx.Done():
					}
				case <-jctx.Done():
				}
			}()
		}
	}
	return
}

func btoi(b bool) int {
	if b {
		return 1
	}
	return 0
}
