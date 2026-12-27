// accelerometer from one set of overhead press, 10 samples per second
const samples = [
  -3, -6, -10, -13, -16, -20, -27, -37, -48, -51, -39, -20, -4, 4, 8, 15, 22, 29, 30, 28,
  23, 20, 17, 13, 7, 2, -1, -2, -3, -4, -4, -4, -5, -5, -2, 4, 6, 4, 1, 1,
  -3, -7, -12, -14, -15, -15, -15, -13, -13, -15, -18, -20, -17, -7, 9, 24, 32, 25, 12, 0,
  -4, -2, 3, 11, 16, 14, 6, 7, 28, 55, 58, 36, 3, -34, -65, -76, -64, -42, -16, 7,
  21, 26, 32, 48, 69, 76, 58, 14, -41, -86, -100, -77, -35, 0, 20, 33, 45, 59, 68, 64,
  42, 0, -52, -90, -90, -58, -20, 5, 19, 30, 45, 57, 60, 49, 25, -11, -55, -87, -85, -52,
  -14, 11, 23, 30, 41, 55, 59, 48, 28, -1, -41, -80, -94, -72, -32, 1, 20, 35, 50, 62,
  64, 53, 36, 15, -12, -46, -76, -79, -56, -23, -1, 12, 23, 38, 54, 59, 51, 33, 9, -24,
  -62, -84, -77, -45, -11, 10, 21, 32, 50, 63, 63, 49, 27, -6, -49, -87, -91, -57, -14, 8,
  15, 23, 36, 51, 59, 52, 32, 7, -23, -59, -84, -81, -52, -17, 9, 27, 44, 62, 72, 68,
  51, 26, -7, -47, -81, -93, -69, -34, -5, 9, 18, 29, 35, 31, 24, 20, 18, 17, 17, 16,
  10, 3, -1, 0, 1, 4, 8, 12, 13, 13, 12, 12, 11, 10, 6, 8, 19, 39, 49, 31,
  -7, -45, -68, -73, -63, -49, -40, -33, -25, -18, -14, -11, -7,
]
// the sample where each rep ends
const reps = [86, 100, 114, 128, 142, 157, 172, 186, 201, 215]

const points = samples.map((value, i) => `${i},${50 - value * 0.44}`)

function draw(i) {
  const count = reps.filter(end => end <= i).length
  document.getElementById('count').textContent = count
  document.getElementById('time').textContent = `0:${String(Math.floor(i / 10)).padStart(2, '0')}`
  document.getElementById('ring').setAttribute('stroke-dasharray', `${count * 10} 100`)
  document.getElementById('line').setAttribute('points', points.slice(0, i + 1).join(' '))
}

const last = samples.length - 1
document.getElementById('line-back').setAttribute('points', points.join(' '))

if (matchMedia('(prefers-reduced-motion: reduce)').matches) {
  draw(last)
} else {
  let i = 50
  setInterval(() => {
    draw(Math.min(i, last))
    i = i < last + 40 ? i + 1 : 0
  }, 100)
}
