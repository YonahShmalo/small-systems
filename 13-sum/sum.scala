import java.nio.ByteBuffer
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.SplittableRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

// The model is a sum. A shard's summary is its table of token-pair counts; the model is the
// summaries added up. So a shard can be taken out again by subtraction, every model that could
// have been trained on a window of the data is two lookups away, and nothing is ever retrained.
val V = 512                                    // tokens: 256 bytes + 256 merges
type Sum = Array[Int]                          // V*V pair counts, then V context counts
def zero: Sum = new Array[Int](V * V + V)
extension (x: Sum)
  def add(y: Sum, sign: Int): Sum = { val z = x.clone; var i = 0; while i < z.length do { z(i) += sign * y(i); i += 1 }; z }
  def |+|(y: Sum) = x.add(y, 1)
  def |-|(y: Sum) = x.add(y, -1)

def summary(lines: Seq[Array[Int]]): Sum =
  val c = zero
  for t <- lines; i <- 1 until t.length do { c(t(i - 1) * V + t(i)) += 1; c(V * V + t(i - 1)) += 1 }
  c

// p(y | x) from the counts, smoothed toward how common y is anywhere
final class Model(val c: Sum):
  val n = (V * V until c.length).map(c(_).toLong).sum
  def uni(y: Int) = (c(V * V + y) + 1.0) / (n + V)
  def p(x: Int, y: Int) = (c(x * V + y) + uni(y)) / (c(V * V + x) + 1.0)
  def row(x: Int) = Vector.tabulate(V)(p(x, _))
  def surprised(x: Int, y: Int) = p(x, y) < uni(y)       // knowing x made y look less likely

// bpe: learn the merges on word counts; the words' final token lists are the encoder
def fuse(s: List[Int], a: Int, b: Int, z: Int): List[Int] = s match
  case `a` :: `b` :: t => z :: fuse(t, a, b, z)
  case x :: t          => x :: fuse(t, a, b, z)
  case Nil             => Nil
def bytes(w: String) = w.getBytes.map(_ & 255).toList
def train(words: Map[String, Int], merges: Int): (Vector[(Int, Int)], Map[String, List[Int]]) =
  (0 until merges).foldLeft((Vector.empty[(Int, Int)], words.map((w, _) => w -> bytes(w)))) { case ((ms, seqs), m) =>
    val cnt = collection.mutable.HashMap.empty[(Int, Int), Int].withDefaultValue(0)
    for (w, s) <- seqs; pair <- s.zip(s.drop(1)) do cnt(pair) += words(w)
    val (a, b) = cnt.maxBy { case ((a, b), c) => (c, -a, -b) }._1
    (ms :+ (a, b), seqs.map((w, s) => w -> (if s.contains(a) then fuse(s, a, b, 256 + m) else s)))
  }

// shards: a Feistel network deals lines to positions; run backwards it says where a line went
def mix(x0: Long, k: Long) =
  val x = (x0 + k * 0x9E3779B97F4A7C15L); val y = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L
  val z = (y ^ (y >>> 27)) * 0x94D049BB133111EBL; z ^ (z >>> 31)
def feistel(i: Long, n: Long, seed: Long, back: Boolean): Long =
  val b = (65 - java.lang.Long.numberOfLeadingZeros(n - 1)) / 2; val m = (1L << b) - 1
  val (l, r) = (if back then 3 to 0 by -1 else 0 to 3).foldLeft((i >>> b, i & m)) { case ((l, r), k) =>
    if back then (r ^ (mix(l, seed + k) & m), l) else (r, l ^ (mix(r, seed + k) & m)) }
  val j = l << b | r
  if j >= n then feistel(j, n, seed, back) else j

// allreduce, folded: every rank's array ends as the sum of them all. Each rank passes chunks round
// a ring per dimension, finishing the chunk it owns across the remaining dimensions in between.
def allreduce(xs: Vector[Sum], dims: List[Int]): Vector[Long] =
  val links = dims.map(_ => Vector.fill(xs.size)(ArrayBlockingQueue[Array[Int]](1)))
  val sent = new Array[Long](xs.size)
  def run(i: Int, lo: Int, hi: Int, d: Int, stride: Int): Unit = if d < dims.size then
    val side = dims(d); val c = i / stride % side
    val in = links(d)(i + ((c + side - 1) % side - c) * stride)
    def chunk(k: Int) = { val j = Math.floorMod(k, side); (lo + j * (hi - lo) / side, lo + (j + 1) * (hi - lo) / side) }
    def send(k: Int) = { val (a, b) = chunk(k); links(d)(i).put(java.util.Arrays.copyOfRange(xs(i), a, b)); sent(i) += 4L * (b - a) }
    for s <- 0 until side - 1 do
      send(c - s); val (a, _) = chunk(c - s - 1); val m = in.take()
      for j <- m.indices do xs(i)(a + j) += m(j)
    val (a, b) = chunk(c + 1); run(i, a, b, d + 1, stride * side)
    for s <- 0 until side - 1 do
      send(c + 1 - s); val m = in.take(); System.arraycopy(m, 0, xs(i), chunk(c - s)._1, m.length)
  xs.indices.map(i => Thread.ofVirtual().start(() => run(i, 0, xs(i).length, 0, 1))).foreach(_.join())
  sent.toVector

// ckpt: a summary is stored under its hash; the checkpoint is the root of a hash tree over the shards
type Hash = Vector[Byte]
def sha(bs: Array[Byte]*): Hash = { val d = MessageDigest.getInstance("SHA-256"); bs.foreach(d.update); d.digest().toVector }
def node(l: Hash, r: Hash) = sha(Array[Byte](1), l.toArray, r.toArray)
def leaf(s: Sum): Hash = { val b = ByteBuffer.allocate(4 * s.length); b.asIntBuffer.put(s); sha(Array[Byte](0), b.array) }
def tree(level: Vector[Hash], i: Int): (Hash, List[Hash]) =
  if level.size == 1 then (level.head, Nil)
  else
    val (root, path) = tree(level.grouped(2).map(g => if g.size == 2 then node(g(0), g(1)) else g(0)).toVector, i / 2)
    (root, if (i ^ 1) < level.size then level(i ^ 1) :: path else path)
def climb(h: Hash, i: Int, n: Int, path: List[Hash]): Hash =
  if n == 1 then h
  else if (i ^ 1) >= n then climb(h, i / 2, (n + 1) / 2, path)
  else climb(if i % 2 == 0 then node(h, path.head) else node(path.head, h), i / 2, (n + 1) / 2, path.tail)

// gate: after n trials with k hits, is the hit rate below or above tau? Valid at every n.
enum Verdict { case Below, Above, Open }
def kl(p: Double, q: Double) =
  def f(a: Double, b: Double) = if a == 0 then 0.0 else a * math.log(a / b)
  f(p, q) + f(1 - p, 1 - q)
def decide(hits: LazyList[Boolean], tau: Double, alpha: Double): (Verdict, Int) =
  val s = hits.scanLeft((0, 0)) { case ((n, k), h) => (n + 1, if h then k + 1 else k) }.tail.map { (n, k) =>
    val p = k.toDouble / n
    (if n * kl(p, tau) < math.log(n * (n + 1.0) / alpha) then Verdict.Open else if p < tau then Verdict.Below else Verdict.Above, n) }
  s.find(_._1 != Verdict.Open).getOrElse((Verdict.Open, s.size))

// spec: one call to the target. The draft guesses k tokens; each is kept with probability
// min(1, p/q), and the first one refused is redrawn from max(0, p - q). The output is exactly p.
def sample(d: Vector[Double], u: Double) = d.scanLeft(0.0)(_ + _).tail.indexWhere(_ > u) match { case -1 => V - 1; case i => i }
def residual(p: Vector[Double], q: Vector[Double]) = { val d = p.zip(q).map((a, b) => (a - b) max 0.0); d.map(_ / d.sum) }
def step(p: Model, q: Model, x: Int, k: Int, r: SplittableRandom): List[Int] =
  if k == 0 then List(sample(p.row(x), r.nextDouble()))
  else
    val y = sample(q.row(x), r.nextDouble())
    if r.nextDouble() * q.p(x, y) < p.p(x, y) then y :: step(p, q, y, k - 1, r)
    else List(sample(residual(p.row(x), q.row(x)), r.nextDouble()))

// ring: one producer, one consumer, two counters; the ordered write of the counter publishes the slot
final class Ring(size: Int):
  private val buf = new Array[Long](size); private val head, tail = AtomicLong()
  def offer(x: Long) = { val t = tail.get; t - head.get < size && { buf((t % size).toInt) = x; tail.lazySet(t + 1); true } }
  def poll() = { val h = head.get; if h == tail.get then -1L else { val x = buf((h % size).toInt); head.lazySet(h + 1); x } }

// batcher: each step, the `slots` requests that have received the fewest tokens get one target call
def serve(p: Model, q: Model, reqs: Vector[(Int, Int)], slots: Int, ring: Ring): (Int, Int, Int) =
  val r = SplittableRandom(5)
  def go(live: Vector[(Int, Int, Int, Int)], next: Int, now: Int, calls: Int, toks: Int): (Int, Int, Int) =
    val due = (now / 2 + 1) min reqs.size                                  // a new request every other step
    val all = live ++ reqs.slice(next, due).map((x, len) => (x, len, 0, now))
    if all.isEmpty && due == reqs.size then (calls, toks, now)
    else
      val (run, wait) = all.sortBy(_._3).splitAt(slots)
      val ran = run.map { (x, len, got, t0) => val out = step(p, q, x, 4, r); (out.last, len, (got + out.size) min len, t0) }
      val (done, left) = ran.partition((_, len, got, _) => got >= len)
      for (_, _, _, t0) <- done do while !ring.offer(now + 1 - t0) do Thread.onSpinWait()
      go(left ++ wait, due, now + 1, calls + run.size, toks + ran.map(_._3).sum - run.map(_._3).sum)
  go(Vector.empty, 0, 0, 0, 0)

enum Job { case Day(d: Int); case Audit; case Remove(s: Int) }

@main def sum(file: String) =
  val lines = String(Files.readAllBytes(Path.of(file))).linesIterator.filter(_.trim.nonEmpty).toVector
  val words = lines.flatMap(_.split("\\s+").filter(_.nonEmpty)).map(" " + _)
  val (merges, enc) = train(words.groupMapReduce(identity)(_ => 1)(_ + _), V - 256)
  val tok = lines.map(l => (10 :: l.split("\\s+").filter(_.nonEmpty).toList.flatMap(w => enc(" " + w))).toArray)
  val vocab = merges.foldLeft(Vector.tabulate(256)(c => Vector(c.toByte)))((v, m) => v :+ (v(m._1) ++ v(m._2)))
  println(s"${lines.size} lines, ${tok.map(_.length).sum} tokens from ${merges.size} merges")

  val (n, shards, ranks, bad, seed) = (lines.size.toLong, 64, 8, 37, 2027L)
  val per = (n * 95 / 100 / shards).toInt                    // 95% into 64 shards, the rest held out
  def at(pos: Int) = feistel(pos, n, seed, false).toInt      // the line dealt to a position
  def scramble(t: Array[Int], r: util.Random) = 10 +: r.shuffle(t.toVector.tail).toArray
  def shard(s: Int): Vector[Array[Int]] =                   // shard `bad` arrives with the tokens of each line shuffled
    val ls = (s * per until (s + 1) * per).toVector.map(i => tok(at(i)))
    if s == bad then { val r = util.Random(9); ls.map(scramble(_, r)) } else ls
  def pairs(ls: Seq[Array[Int]]) = ls.to(LazyList).flatMap(t => t.zip(t.tail))
  val held = pairs((shards * per until n.toInt).map(i => tok(at(i)))).toVector
  def rate(m: Model, ps: Seq[(Int, Int)]) = ps.count(m.surprised).toDouble / ps.size
  def perplexity(m: Model) = math.exp(-held.map((x, y) => math.log(m.p(x, y))).sum / held.size)

  // the week: eight shards arrive a day, one per rank; an audit every other day; an urgent job jumps the queue
  var queue = (0 until 8).toList.flatMap(d => if d % 2 == 1 then List(Job.Day(d), Job.Audit) else List(Job.Day(d)))
  var (ls, hs, m, root) = (Vector.empty[Sum], Vector.empty[Hash], zero, sha())
  var snaps = Vector.empty[(Long, Sum)]                      // each published model, and the shards in it as bits
  var (audited, agree, found, fixMs) = (0, true, "", 0.0)
  val (empty, sends) = (leaf(zero), 2L * 7 * 4 * zero.length / 8)
  def hex(h: Hash) = h.take(6).map(b => f"$b%02x").mkString
  while queue.nonEmpty do
    val job = queue.head; queue = queue.tail
    job match
      case Job.Day(d) =>
        val day = Vector.tabulate(ranks)(r => summary(shard(d * ranks + r)))
        val xs = day.map(_.clone)
        val sent = allreduce(xs, List(2, 2, 2))
        agree &&= xs.forall(java.util.Arrays.equals(_, xs(0))) && sent.forall(_ == sends)
        ls ++= day; hs ++= day.map(leaf); m = m |+| xs(0); root = tree(hs, 0)._1
        snaps :+= (snaps.lastOption.fold(0L)(_._1) | 0xFFL << d * ranks, m)
      case Job.Audit =>                                      // each new shard is judged by the model of all the others
        val tau = 2 * rate(Model(m), held)
        for s <- audited until ls.size do
          val rest = Model(m |-| ls(s))
          val (v, used) = decide(pairs(shard(s)).map(rest.surprised), tau, 0.05 / shards)
          if v != Verdict.Below then
            val out = rate(rest, pairs(shard(s)))
            found = f"shard $s flagged after $used tokens; the other shards are surprised by $out%.2f of it, the line is $tau%.2f"
            queue = Job.Remove(s) :: queue
        audited = ls.size
      case Job.Remove(s) =>
        val t0 = System.nanoTime
        val path = tree(hs, s)._2
        val tainted = snaps.count((bits, _) => (bits >>> s & 1) == 1)
        m = m |-| ls(s)                                      // the whole unlearning
        snaps = snaps.map((bits, x) => if (bits >>> s & 1) == 1 then (bits & ~(1L << s), x |-| ls(s)) else (bits, x))
        val (gone, old) = (ls(s), root)
        ls = ls.updated(s, zero); hs = hs.updated(s, empty); root = tree(hs, 0)._1
        fixMs = (System.nanoTime - t0) / 1e6
        assert(climb(leaf(gone), s, hs.size, path) == old && climb(empty, s, hs.size, path) == root)
        assert((s * per until (s + 1) * per).forall(i => feistel(at(i), n, seed, true) / per == s))
        val back = (0 until 3).map(i => at(s * per + i) + 1).mkString(", ")
        val behind = queue.count(_.isInstanceOf[Job.Day])
        println(s"day ${ls.size / ranks - 1}: $found")
        println(f"removed in $fixMs%.2f ms by subtraction: the model, $tainted tainted snapshots and the checkpoint; $behind days of ingest waited")
        println(s"proof: the same ${path.size} hashes climb to root ${hex(old)} with the shard and to ${hex(root)} with an empty leaf")
        println(s"the shuffle run backwards names its $per lines in the file: $back, ...")
  assert(agree)
  println(s"8 ranks folded 2x2x2 summed each day: all agree, each sent $sends bytes for a ${4 * zero.length}-byte table")

  def time[A](f: => A) = { val t = System.nanoTime; val x = f; (x, (System.nanoTime - t) / 1e6) }
  val (scratch, ms) = time((0 until shards).filter(_ != bad).map(s => summary(shard(s))).reduce(_ |+| _))
  assert(java.util.Arrays.equals(m, scratch))
  println(f"the repaired model equals the model retrained without shard $bad, bit for bit; retraining took $ms%.0f ms (${ms / fixMs}%.0fx)")

  val pre = ls.scanLeft(zero)(_ |+| _)                       // sums have inverses, so prefixes give every window
  val r = util.Random(3)
  val ts = for _ <- 1 to 200 yield
    val i = r.nextInt(shards); val j = i + 1 + r.nextInt(shards - i)
    val (a, ta) = time(pre(j) |-| pre(i)); val (b, tb) = time(ls.slice(i, j).reduce(_ |+| _))
    assert(java.util.Arrays.equals(a, b)); (ta, tb)
  val (sub, add) = (ts.map(_._1).sum / 200, ts.map(_._2).sum / 200)
  println(f"${shards * (shards + 1) / 2} window models and $shards leave-one-out models are one subtraction each: " +
    f"200 random windows match, $sub%.2f ms against $add%.2f ms re-adding")

  val (dirty, clean) = (Model(m |+| summary(shard(bad))), Model(m))
  def top(mm: Model) = Vector.tabulate(V)(x => (0 until V).maxBy(mm.p(x, _)))
  val (td, tc) = (top(dirty), top(clean))
  val acc = held.to(LazyList).collect { case (x, y) if (td(x) == y) != (tc(x) == y) => tc(x) == y }
  val odds = held.to(LazyList).collect { case (x, y) if dirty.p(x, y) != clean.p(x, y) => clean.p(x, y) > dirty.p(x, y) }
  val (v, used) = decide(odds, 0.5, 0.05)
  println(f"held-out perplexity ${perplexity(dirty)}%.2f with the bad shard, ${perplexity(clean)}%.2f without, over ${held.size} tokens")
  println(s"duel on top-1 accuracy: ${decide(acc, 0.5, 0.05)._1}, the models disagree on ${acc.size} tokens")
  println(f"duel on better odds for the true token: $v after $used tokens, the repaired model wins ${odds.count(identity) * 100.0 / odds.size}%.1f%%")

  val (target, draft) = (clean, Model(snaps(0)._2))          // the draft is day 0's model: an earlier part of the same sum
  for x <- 0 until V do
    val (p, q) = (target.row(x), draft.row(x)); val res = residual(p, q); val keep = p.zip(q).map(_ min _)
    assert((0 until V).forall(y => math.abs(keep(y) + (1 - keep.sum) * res(y) - p(y)) < 1e-12))
  val (ring, gen) = (Ring(1024), SplittableRandom(4))
  val reqs = Vector.fill(300)((10, (8 / math.pow(1 - gen.nextDouble(), 1 / 1.3)).toInt min 400))
  val wait = collection.mutable.ArrayBuffer.empty[Long]
  val reader = Thread.ofPlatform().start { () =>
    while wait.size < reqs.size do { val x = ring.poll(); if x >= 0 then wait += x else Thread.onSpinWait() } }
  val (calls, toks, steps) = serve(target, draft, reqs, 8, ring)
  reader.join()
  val w = wait.sorted
  println(f"served ${reqs.size} requests from the repaired model, drafted by day 0's: ${toks.toDouble / calls}%.2f tokens per target call, " +
    f"exact for all $V contexts; wait p50 ${w(150)}, p99 ${w(297)} of $steps steps")
  val text = Iterator.iterate(List(10))(s => s ++ step(target, draft, s.last, 4, gen)).dropWhile(_.size < 40).next()
  println("a sample: " + String(text.flatMap(vocab).toArray).trim.replace('\n', '/'))
