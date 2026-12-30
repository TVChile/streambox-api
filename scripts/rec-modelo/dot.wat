(module
  (memory (export "m") 1)
  ;; out[a] = (add ? out[a] : 0) + w * suma(q[k] * p[a*d + k]) con enteros de 8 bits; d múltiplo de 16
  (func (export "dots") (param $q i32) (param $p i32) (param $n i32) (param $d i32) (param $out i32) (param $w f32) (param $add i32)
    (local $a i32) (local $k i32) (local $s v128) (local $x v128) (local $y v128) (local $v f32)
    (block $end (loop $rows
      (br_if $end (i32.ge_u (local.get $a) (local.get $n)))
      (local.set $s (v128.const i32x4 0 0 0 0)) (local.set $k (i32.const 0))
      (loop $dims
        (local.set $x (v128.load (i32.add (local.get $q) (local.get $k))))
        (local.set $y (v128.load (local.get $p)))
        (local.set $s (i32x4.add (local.get $s) (i32x4.add
          (i32x4.dot_i16x8_s (i16x8.extend_low_i8x16_s (local.get $x)) (i16x8.extend_low_i8x16_s (local.get $y)))
          (i32x4.dot_i16x8_s (i16x8.extend_high_i8x16_s (local.get $x)) (i16x8.extend_high_i8x16_s (local.get $y))))))
        (local.set $p (i32.add (local.get $p) (i32.const 16)))
        (local.set $k (i32.add (local.get $k) (i32.const 16)))
        (br_if $dims (i32.lt_u (local.get $k) (local.get $d))))
      (local.set $v (f32.mul (local.get $w) (f32.convert_i32_s (i32.add
        (i32.add (i32x4.extract_lane 0 (local.get $s)) (i32x4.extract_lane 1 (local.get $s)))
        (i32.add (i32x4.extract_lane 2 (local.get $s)) (i32x4.extract_lane 3 (local.get $s)))))))
      (if (local.get $add) (then (local.set $v (f32.add (local.get $v) (f32.load (local.get $out))))))
      (f32.store (local.get $out) (local.get $v))
      (local.set $out (i32.add (local.get $out) (i32.const 4)))
      (local.set $a (i32.add (local.get $a) (i32.const 1)))
      (br $rows))))
)
