"""Train an on-device streaming recognizer. No future frames are used at inference."""

import time
import argparse
from pathlib import Path

import torch
from torch import nn
from torch.nn import functional as F
import numpy as np
from stream_targets import CLASSES


class Student(nn.Module):
    def __init__(self, kind):
        super().__init__()
        self.kind = kind
        self.has_spectrum = kind in ('hybrid', 'signal')
        self.has_embedding = kind != 'signal'
        width = 0
        if self.has_spectrum:
            self.filterbank = nn.ModuleList(
                [
                    nn.Conv2d(10, 12, (1, 4), (1, 2)),
                    nn.Conv2d(12, 16, (3, 4), (1, 2)),
                    nn.Conv2d(16, 16, (3, 4), (1, 2)),
                ]
            )
            self.colour = nn.Linear(128, 40)
            width += 40
        if self.has_embedding:
            self.features = nn.Linear(1056, 64)
            width += 64
        self.context = nn.Linear(3 * width, 48)
        self.decisions = nn.Linear(3 * 48, 4)
        self.aux = nn.Linear(48, len(CLASSES))

    @staticmethod
    def tap(x, distance):
        t = x.shape[1]
        pad = F.pad(x, (0, 0, distance * 2, 0))
        return torch.cat((x, pad[:, distance : distance + t], pad[:, :t]), dim=-1)

    def forward(self, x, mel, valid):
        parts = []
        if self.has_spectrum:
            b, t = mel.shape[:2]
            s = mel.view(b, t, 5, 64, 2).permute(0, 2, 4, 1, 3).reshape(b, 10, t, 64)
            for layer in self.filterbank:
                s = F.relu(layer(F.pad(s, (1, 1, layer.kernel_size[0] - 1, 0))))
                s = s * valid[:, None, :, None]
            a = self.colour(s.permute(0, 2, 3, 1).reshape(b, t, 128))
            parts.append(F.relu(a))
        if self.has_embedding:
            parts.append(F.relu(self.features(F.dropout(x, 0.23, self.training))))
        z = F.dropout(torch.cat(parts, dim=-1), 0.18, self.training)
        z = z * valid.unsqueeze(-1)
        h = F.relu(self.context(self.tap(z, 1))) * valid.unsqueeze(-1)
        prediction = self.decisions(self.tap(F.dropout(h, 0.14, self.training), 2))
        return prediction, self.aux(h)


def loss_for(pred, aux, info, use_teacher, epoch):
    active, valid = info[:, :, 0], info[:, :, 1]
    truth = info[:, 0, 2:5]
    home = info[:, 0, 5]
    mask = valid[:, :, None] * (1 - truth[:, None, :] * (1 - active[:, :, None]))
    y = info[:, :, 7 : 7 + len(CLASSES)]
    uncertainty = info[:, :, 7 + len(CLASSES) : 7 + 2 * len(CLASSES)]
    cue = torch.stack(
        [torch.maximum(y[:, :, 0], y[:, :, 1]), torch.maximum(y[:, :, 7], 0.5 * y[:, :, 6]), y[:, :, 14]],
        -1,
    )
    adapted = info.shape[-1] > 7 + 2 * len(CLASSES)
    if adapted:
        anchor, known = info[:, :, -2], info[:, :, -1]
        cue[:, :, 0] = torch.maximum(cue[:, :, 0], anchor)
    logits = pred[:, :, :3]
    # Pick a localized response within the annotated window. Train the hardest
    # negative frame as well as the rest of each clip.
    guide = (cue * truth[:, None, :]) * max(0.0, 6.0 - epoch * 0.4) if use_teacher else 0
    attention = ((logits * 2.5 + guide) + (mask - 1) * 1e4).detach().softmax(dim=1)
    scores = (attention * logits).sum(dim=1)
    bag = F.binary_cross_entropy_with_logits(scores, truth, reduction='none')
    cost = (
        bag
        * (1.0 + truth * torch.tensor([1.6, 3.0, 1.6], device=truth.device))
        * torch.tensor([1.0, 0.7, 0.45], device=truth.device)
    ).sum(dim=1)

    # Strong residential annotations provide frame-level boundary supervision.
    # Weakly labelled clips teach localization only when corroborated.
    weak = (cue.detach() * 3).clamp(max=1) if use_teacher else torch.zeros_like(cue)
    focus = truth[:, None, :] * active[:, :, None]
    support = torch.maximum(weak, home[:, None, None])
    pos = focus * (0.15 + 0.85 * support)
    # Exclude brief margins at the end of an event from hard negative mining.
    gap = F.max_pool1d(F.pad(active[:, None, :], (4, 1)), 6, 1).squeeze(1)
    neg = (1.0 - truth[:, None, :]) + (1.0 - gap[:, :, None]) * truth[:, None, :] * home[:, None, None]
    weights = (pos + neg) * valid[:, :, None]
    frame = F.binary_cross_entropy_with_logits(logits, focus, reduction='none')
    cost += 0.7 * ((frame * weights).sum(1) / weights.sum(1).clamp(min=1)).sum(1)
    outside = (1 - gap) * valid * home[:, None] * truth[:, 0:1]
    cost += 0.45 * F.softplus((logits[:, :, 0] + (outside - 1) * 1e4).amax(1))
    # Dedicated early evidence for ringing, separate from a final event.
    ring = (focus[:, :, 0] + focus[:, :, 1]).clamp(max=1)
    trust = (home[:, None] + (1 - ring) * (1 - truth[:, :2].sum(1, keepdim=True))).clamp(0, 1)
    cost += (
        0.5
        * (F.binary_cross_entropy_with_logits(pred[:, :, 3], ring, reduction='none') * valid * trust).sum(1)
        / valid.sum(1)
    )
    if use_teacher:
        confidence = (1 - uncertainty * 2).clamp(0.1, 1.0)
        target = y.clamp(0.0001, 0.9999) ** 0.65
        divergence = F.binary_cross_entropy_with_logits(aux, target, reduction='none')
        mass = (divergence * confidence * (1 + 3 * target)).sum(-1)
        cost += 0.24 * (mass * valid).sum(1) / valid.sum(1)
    if adapted:
        # Temperature-scaled frame scores from a task-specific linear probe
        # on four frozen teacher encoders. Do not fit on validation folds.
        conf = known * valid * (0.2 + torch.abs(anchor - 0.5) * 1.6) * (1 + anchor * 2.0)
        transfer = F.binary_cross_entropy_with_logits(logits[:, :, 0] / 1.6, anchor, reduction='none')
        cost += 1.8 * (transfer * conf).sum(1) / conf.sum(1).clamp(min=1.0)
    return (cost * info[:, 0, 6]).mean()


def train(src, dst, kind, epochs, folds, device, seed, use_teacher, adapt):
    dst.mkdir(exist_ok=True, parents=True)
    with np.load(src / 'index.npz', allow_pickle=False) as idx:
        lengths = idx['sizes']
        group = idx['folds']
        if not np.array_equal(np.unique(group), np.arange(4)) or not set(folds) <= {-1, 0, 1, 2, 3}:
            raise ValueError('Invalid creator folds')
        if use_teacher and not len(idx['models']):
            raise ValueError('Missing teacher scores')
    starts = lengths.cumsum() - lengths
    arrays = [torch.from_numpy(np.load(src / (k + '.npy'))).to(device) for k in ['x', 'm', 'info']]
    for fold in folds:
        if adapt:
            guide = torch.as_tensor(np.load(src / f'guide{fold}.npy'), device=device, dtype=torch.float16)
            arrays[2] = torch.cat((arrays[2][:, : 7 + 2 * len(CLASSES)], guide), dim=1)
        start = time.monotonic()
        torch.manual_seed(seed)
        rng = np.random.default_rng(seed)
        model = Student(kind).to(device)
        opt = torch.optim.AdamW(model.parameters(), lr=0.003, weight_decay=0.02)
        rows = np.argsort(lengths, kind='stable')
        rows = rows[group[rows] != fold]
        for epoch in range(1, epochs + 1):
            if epoch in (int(0.55 * epochs), int(0.85 * epochs)):
                opt.param_groups[0]['lr'] *= 0.4
            blocks = []
            for chunk in np.array_split(rows, 18):
                sh = rng.permutation(chunk)
                batch = max(8, min(128, 6400 // max(lengths[chunk])))
                blocks.extend(sh[j : j + batch] for j in range(0, len(sh), batch))
            total = torch.zeros((), device=device)
            for b in rng.permutation(len(blocks)):
                ix = blocks[b]
                n = lengths[ix]
                offset = np.arange(max(n))[None, :]
                ids = np.minimum(offset, n[:, None] - 1) + starts[ix, None]
                loc = torch.as_tensor(ids, device=device)
                x, m, info = [v[loc].float() for v in arrays]
                valid = torch.as_tensor(offset < n[:, None], device=device, dtype=torch.float32)
                info *= valid.unsqueeze(-1)
                pred, aux = model(x, m, valid)
                cost = loss_for(pred, aux, info, use_teacher, epoch)
                opt.zero_grad(set_to_none=True)
                cost.backward()
                nn.utils.clip_grad_norm_(model.parameters(), 2.0)
                opt.step()
                total += cost.detach()
            if not torch.isfinite(total):
                raise ValueError('Divergent training')
            print(
                fold,
                epoch,
                round(total.item() / len(blocks), 4),
                round(time.monotonic() - start, 2),
                flush=True,
            )
            if epoch in (6, 12, epochs):
                np.savez(
                    dst / f'fold{fold}_{epoch}.npz',
                    **{k: v.cpu().detach().numpy() for k, v in model.state_dict().items()},
                )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('src', type=Path)
    parser.add_argument('dst', type=Path)
    parser.add_argument('--device', default='cpu')
    parser.add_argument('--threads', type=int, default=4)
    parser.add_argument('--kind', choices=('hybrid', 'signal', 'transfer'), default='hybrid')
    parser.add_argument('--epochs', type=int, default=22)
    parser.add_argument('--folds', type=int, nargs='+', default=[0, 1, 2, 3, -1])
    parser.add_argument('--seed', type=int, default=1515)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--adapt', action='store_true')
    mode.add_argument('--supervised', action='store_true')
    args = parser.parse_args()
    torch.set_num_threads(args.threads)
    if args.device == 'cuda':
        torch.set_float32_matmul_precision('high')
    train(
        args.src,
        args.dst,
        args.kind,
        args.epochs,
        args.folds,
        args.device,
        args.seed,
        not args.supervised,
        args.adapt,
    )


if __name__ == '__main__':
    main()
