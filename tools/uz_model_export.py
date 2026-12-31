"""
Export scikit-learn models to the model file read by UltraZoom SR (Spectroscopy > MODEL > Import).

Typical use, starting from the table exported by the app (MODEL > Export -> ..._data.csv):

    import pandas as pd
    from sklearn.ensemble import RandomForestClassifier
    from uz_model_export import load_table, export_model

    df = load_table("UZ_MODEL_oil_..._data.csv")           # columns are renamed to the formula names of the app
    feats = ["AR", "AG", "AB", "rn", "gn"]                  # any formula of the app is also allowed, e.g. "AB^2", "log(R/G)"
    clf = RandomForestClassifier(n_estimators=60, max_depth=8).fit(df[feats], df["label"])
    export_model(clf, feats, name="oil type", path="oil_type.json")

Supported: LinearRegression, Ridge, Lasso, ElasticNet, PLSRegression, LogisticRegression, LinearDiscriminantAnalysis,
MLPRegressor, MLPClassifier, DecisionTree*, RandomForest*, ExtraTrees*, GradientBoostingRegressor, SVR, SVC,
alone or as the last step of a Pipeline whose other step is a StandardScaler.
Features that are formulas (not plain column names) must be computed for training with the same formula.
"""
import json
import numpy as np


def load_table(path):
    """Read the ..._data.csv written by the app; the CIELAB columns a_lab / b_lab become a / b as in the formula language."""
    import pandas as pd
    df = pd.read_csv(path, sep=";")
    return df.rename(columns={"a_lab": "a", "b_lab": "b"})


def _f(a):
    return np.asarray(a, dtype=float).tolist()


def _tree(t, classify, scale=1.0):
    val = t.value[:, 0, :] if classify else t.value[:, 0, 0] * scale
    return {"children_left": t.children_left.tolist(), "children_right": t.children_right.tolist(),
            "feature": t.feature.tolist(), "threshold": _f(t.threshold), "value": _f(val)}


def export_model(model, features, name, unit="", path=None, note="", y_mean=0.0, y_scale=1.0):
    """Return the model as a dict (and write it to `path` as JSON). y_mean / y_scale undo a standardisation of the target (MLP only)."""
    scaler = None
    if hasattr(model, "steps"):                      # Pipeline: [StandardScaler, estimator]
        for _, step in model.steps[:-1]:
            if type(step).__name__ != "StandardScaler":
                raise ValueError("only a StandardScaler may precede the estimator")
            scaler = step
        model = model.steps[-1][1]
    kind = type(model).__name__
    classify = hasattr(model, "classes_")
    out = {"name": name, "unit": unit, "note": note, "type": "class" if classify else "quant", "features": list(features)}
    if classify:
        out["classes"] = [str(c) for c in model.classes_]
    if scaler is not None:
        out["mean"] = _f(scaler.mean_) if scaler.with_mean else [0.0] * len(features)
        out["scale"] = _f(scaler.scale_) if scaler.with_std else [1.0] * len(features)

    if kind in ("LinearRegression", "Ridge", "Lasso", "ElasticNet", "PLSRegression", "BayesianRidge", "HuberRegressor"):
        out["algorithm"] = "linear"
        out["coef"] = _f(np.ravel(model.coef_))
        # the constant is read from a prediction at zero: PLS centres the data internally, so intercept_ alone is not it
        out["intercept"] = float(np.ravel(model.predict(np.zeros((1, len(features)))))[0])
    elif kind in ("LogisticRegression", "LinearDiscriminantAnalysis", "RidgeClassifier", "LinearSVC", "SGDClassifier"):
        out["algorithm"] = "linear"
        out["class_coef"] = _f(np.atleast_2d(model.coef_))
        out["class_intercept"] = _f(np.ravel(model.intercept_))
    elif kind in ("MLPRegressor", "MLPClassifier"):
        out["algorithm"] = "mlp"
        n = len(model.coefs_)
        out["layers"] = [{"W": _f(w.T), "b": _f(b), "activation": model.activation if i < n - 1 else model.out_activation_}
                         for i, (w, b) in enumerate(zip(model.coefs_, model.intercepts_))]
        if not classify:
            out["y_mean"], out["y_scale"] = float(y_mean), float(y_scale)
    elif kind.startswith(("DecisionTree", "ExtraTree")) and hasattr(model, "tree_"):
        out["algorithm"] = "forest"; out["aggregate"] = "mean"; out["trees"] = [_tree(model.tree_, classify)]
    elif kind.startswith(("RandomForest", "ExtraTrees")):
        out["algorithm"] = "forest"; out["aggregate"] = "mean"
        out["trees"] = [_tree(e.tree_, classify) for e in model.estimators_]
    elif kind == "GradientBoostingRegressor":
        out["algorithm"] = "forest"; out["aggregate"] = "sum"
        out["trees"] = [_tree(e[0].tree_, False, model.learning_rate) for e in model.estimators_]
        out["base"] = float(np.ravel(model.init_.predict(np.zeros((1, len(features)))))[0])
    elif kind in ("SVR", "SVC", "NuSVR", "NuSVC"):
        out["algorithm"] = "svm"; out["kernel"] = model.kernel
        out["gamma"] = float(model._gamma); out["coef0"] = float(model.coef0); out["degree"] = int(model.degree)
        out["support_vectors"] = _f(model.support_vectors_); out["dual_coef"] = _f(model.dual_coef_); out["intercept"] = _f(model.intercept_)
        if classify:
            out["n_support"] = model.n_support_.tolist()
    else:
        raise ValueError("model type not supported: " + kind)
    if path:
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(out, fh)
    return out
