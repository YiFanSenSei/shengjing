"""Export a standalone float32 Lite model and verify it on held-out feature shapes."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np

from train_chime_cnn import tf, normalize, windows, cached, source_rows
from room_audio import HERE


def export(model_path, folder, out):
    model = tf.keras.models.load_model(model_path,compile=False)
    # Freeze the inference graph explicitly, including batch-normalization statistics.
    from tensorflow.python.framework.convert_to_constants import convert_variables_to_constants_v2
    @tf.function(input_signature=[tf.TensorSpec([1,40,64,1], tf.float32)])
    def inference(audio):
        return model(audio,training=False)
    frozen = convert_variables_to_constants_v2(inference.get_concrete_function())
    converter = tf.lite.TFLiteConverter.from_concrete_functions([frozen])
    raw = converter.convert()
    lite = tf.lite.Interpreter(model_content=raw,num_threads=1)
    lite.allocate_tensors()
    x, = lite.get_input_details()
    y, = lite.get_output_details()
    if (x['shape'].tolist()!=[1,40,64,1] or y['shape'].tolist()!=[1,2]
            or x['dtype']!=np.float32 or y['dtype']!=np.float32):
        raise ValueError('Unexpected model contract')
    # This is a format parity check, not a performance evaluation.
    batch = []
    for r,label,f in source_rows(HERE/'chime-audit.json'):
        m = cached(folder,r)[0]
        seq = windows(m)
        batch.append(seq[len(seq)//2])
    batch = normalize(np.stack(batch))[...,None]
    original = model(batch,training=False).numpy()
    values = []
    for item in batch:
        lite.set_tensor(x['index'],item[None])
        lite.invoke()
        values.append(lite.get_tensor(y['index'])[0])
    delta = float(np.max(np.abs(np.stack(values)-original)))
    if not np.isfinite(delta) or delta>1e-3:
        raise ValueError('Conversion drift')
    out.write_bytes(raw)
    return dict(sha256=hashlib.sha256(raw).hexdigest(), bytes=len(raw), samples=len(batch),
                parameters=model.count_params(), max_abs_logit_error=delta)


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('model','cache','output'):
        parser.add_argument(arg,type=Path)
    args = parser.parse_args()
    result = export(args.model,args.cache,args.output)
    args.output.with_suffix('.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf8')
    print(result)
