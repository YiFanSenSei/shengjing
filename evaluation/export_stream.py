"""Quantize and export only inference layers, omitting auxiliary teacher heads."""

import argparse
from pathlib import Path

import numpy as np

import export_duplex

SHAPES = [(12, 10, 1, 4), (16, 12, 3, 4), (16, 16, 3, 4), (40, 128), (64, 1056), (48, 312), (4, 144)]


def params(path):
    values = []
    with np.load(path, allow_pickle=False) as data:
        layers = (
            'filterbank.0',
            'filterbank.1',
            'filterbank.2',
            'colour',
            'features',
            'context',
            'decisions',
        )
        for k, shape in zip(layers, SHAPES, strict=True):
            w, b = data[k + '.weight'], data[k + '.bias']
            if w.shape != shape or b.shape != shape[:1]:
                raise ValueError('Incompatible trained layer ' + k)
            values.extend((w.transpose(2, 3, 1, 0) if w.ndim == 4 else w.T, b))
    return values


def export(model):
    return (
        export_duplex.export(params(model))
        .replace('DuplexWeights', 'StreamWeights')
        .replace('evaluation/export_duplex.py', 'evaluation/export_stream.py')
    )


def write(src, dst, epochs, folds):
    for f in folds:
        output = dst / ('full' if f < 0 else f'fold{f}')
        output.mkdir(exist_ok=True, parents=True)
        (output / 'StreamWeights.java').write_text(
            export(src / f'fold{f}_{epochs}.npz'), encoding='utf8', newline='\n'
        )


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('source', type=Path)
    cli.add_argument('output', type=Path)
    cli.add_argument('--epochs', type=int, default=22)
    cli.add_argument('--folds', type=int, nargs='+', default=[0, 1, 2, 3, -1])
    args = cli.parse_args()
    write(args.source, args.output, args.epochs, args.folds)
