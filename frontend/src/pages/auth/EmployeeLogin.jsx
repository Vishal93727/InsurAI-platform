// @ts-nocheck
import React, { useEffect, useState } from "react";
import { useNavigate, Link } from "react-router-dom";
import axios from "axios";
import { API_BASE_URL } from "../../config";
import AuthLayout from "./components/AuthLayout";
import empAuthImage from "../../assets/emp-auth-image.png";
import { InlineSpinner } from "../../components/loading";
import "bootstrap/dist/css/bootstrap.min.css";

const getErrorMessage = (data, fallback) => {
  if (typeof data === "string") return data;
  if (typeof data?.message === "string") return data.message;
  return fallback;
};

export default function EmployeeLogin() {
  const navigate = useNavigate();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [phoneNumber, setPhoneNumber] = useState("");
  const [challengeId, setChallengeId] = useState("");
  const [verificationCode, setVerificationCode] = useState("");
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  const [verifying, setVerifying] = useState(false);
  const [resendCooldown, setResendCooldown] = useState(0);
  const [showPassword, setShowPassword] = useState(false);
  const [rememberMe, setRememberMe] = useState(false);

  useEffect(() => {
    if (resendCooldown <= 0) return undefined;
    const timer = setTimeout(() => setResendCooldown((remaining) => remaining - 1), 1000);
    return () => clearTimeout(timer);
  }, [resendCooldown]);

  const handleLogin = async (e) => {
    e.preventDefault();
    setLoading(true);
    setError("");

    try {
      const res = await axios.post(`${API_BASE_URL}/auth/login`, {
        email: email.trim().toLowerCase(),
        password,
        phoneNumber,
      });

      const data = res.data;

      if (!data?.verificationRequired || !data.challengeId) {
        throw new Error("Invalid login response: phone verification was not started");
      }

      setChallengeId(data.challengeId);
      setVerificationCode("");
      setResendCooldown(60);
    } catch (err) {
      if (err.response) {
        const status = err.response.status;
        if (status === 404) {
          setError("User not found. Please check your email or register.");
        } else if (status === 401) {
          setError(getErrorMessage(err.response.data, "Credentials or mobile number are incorrect."));
        } else if (status === 503) {
          setError(getErrorMessage(err.response.data, "Mobile verification is temporarily unavailable."));
        } else {
          setError(getErrorMessage(err.response.data, "Login failed. Please try again later."));
        }
      } else {
        setError(err.message || "Network error. Please check your connection.");
      }
    } finally {
      setLoading(false);
    }
  };

  const handleResendLoginCode = async () => {
    setVerifying(true);
    setError("");

    try {
      const response = await axios.post(`${API_BASE_URL}/auth/login`, {
        email: email.trim().toLowerCase(),
        password,
        phoneNumber,
      });
      if (!response.data?.verificationRequired || !response.data.challengeId) {
        throw new Error("Could not start phone verification.");
      }
      setChallengeId(response.data.challengeId);
      setVerificationCode("");
      setResendCooldown(60);
    } catch (err) {
      setError(getErrorMessage(
        err.response?.data,
        err.message || "Could not resend the verification code."
      ));
    } finally {
      setVerifying(false);
    }
  };

  const handleVerifyLogin = async (e) => {
    e.preventDefault();
    setVerifying(true);
    setError("");

    try {
      const response = await axios.post(`${API_BASE_URL}/auth/login/verify`, {
        challengeId,
        code: verificationCode,
      });
      const data = response.data;
      if (!data?.token) {
        throw new Error("Invalid verification response: no login token found");
      }

      localStorage.setItem("token", data.token);
      localStorage.setItem("role", data.role?.toLowerCase() || "employee");
      localStorage.setItem("name", data.name || "");
      localStorage.setItem("employeeId", data.employeeId || "");
      localStorage.setItem("id", data.id || "");
      navigate("/employee/dashboard", { replace: true });
    } catch (err) {
      setError(
        getErrorMessage(
          err.response?.data,
          err.message || "The code could not be verified. Please try again."
        )
      );
    } finally {
      setVerifying(false);
    }
  };

  return (
    <AuthLayout
      title="Welcome back"
      subtitle="Sign in to access your employee dashboard"
      switchText="Don't have an account?"
      switchLink="/employee/register"
      switchLabel="Sign up"
      image={empAuthImage}
    >
      {error && (
        <div className="auth-alert auth-alert--error">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
            <circle cx="12" cy="12" r="10" />
            <line x1="12" y1="8" x2="12" y2="12" />
            <line x1="12" y1="16" x2="12.01" y2="16" />
          </svg>
          {error}
        </div>
      )}

      {!challengeId ? (
      <form onSubmit={handleLogin} autoComplete="on">
        <div className="auth-field">
          <label className="auth-field__label" htmlFor="employee-email">
            Email address
          </label>
          <input
            id="employee-email"
            name="username"
            type="email"
            autoComplete="username"
            className={`auth-field__input ${error ? "auth-field__input--error" : ""}`}
            placeholder="you@company.com"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            required
          />
        </div>

        <div className="auth-field">
          <label className="auth-field__label" htmlFor="employee-phone">
            Mobile number
          </label>
          <input
            id="employee-phone"
            name="tel"
            type="tel"
            autoComplete="tel"
            className="auth-field__input"
            placeholder="+14155552671"
            value={phoneNumber}
            onChange={(e) => setPhoneNumber(e.target.value)}
            required
          />
          <span className="auth-field__hint">Use the mobile number registered to your account, with country code.</span>
        </div>

        <div className="auth-field">
          <label className="auth-field__label" htmlFor="employee-password">
            Password
          </label>
          <div className="auth-field__password-wrapper">
            <input
              id="employee-password"
              name="password"
              type={showPassword ? "text" : "password"}
              autoComplete="current-password"
              className="auth-field__input"
              placeholder="Enter your password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
            />
            <button
              type="button"
              className="auth-field__toggle"
              onClick={() => setShowPassword((prev) => !prev)}
              aria-label={showPassword ? "Hide password" : "Show password"}
            >
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                {showPassword ? (
                  <>
                    <path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94" />
                    <path d="M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8s-4 8-11 8" />
                    <line x1="1" y1="1" x2="23" y2="23" />
                  </>
                ) : (
                  <>
                    <path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z" />
                    <circle cx="12" cy="12" r="3" />
                  </>
                )}
              </svg>
            </button>
          </div>
        </div>

        <div className="auth-actions">
          <label className="auth-checkbox">
            <input
              type="checkbox"
              className="auth-checkbox__input"
              checked={rememberMe}
              onChange={(e) => setRememberMe(e.target.checked)}
            />
            <span className="auth-checkbox__label">Remember me</span>
          </label>
          <Link to="/employee/forgot-password" className="auth-link">
            Forgot password?
          </Link>
        </div>

        <button type="submit" className="auth-btn auth-btn--primary" disabled={loading}>
          {loading ? (
            <>
              <InlineSpinner size="sm" variant="white" />
              <span style={{ marginLeft: '8px' }}>Signing in...</span>
            </>
          ) : (
            "Sign in"
          )}
        </button>
      </form>
      ) : (
        <form onSubmit={handleVerifyLogin} autoComplete="on">
          <div className="auth-notice" role="status">
            Enter the 6-digit code sent to your mobile number to finish signing in.
          </div>
          <div className="auth-field">
            <label className="auth-field__label" htmlFor="login-phone-code">
              Verification code
            </label>
            <input
              id="login-phone-code"
              name="one-time-code"
              type="text"
              inputMode="numeric"
              autoComplete="one-time-code"
              className="auth-field__input"
              placeholder="6-digit code"
              value={verificationCode}
              onChange={(e) => setVerificationCode(e.target.value.replace(/\D/g, "").slice(0, 6))}
              required
            />
          </div>
          <button type="submit" className="auth-btn auth-btn--primary" disabled={verifying || verificationCode.length !== 6}>
            {verifying ? "Verifying..." : "Verify and sign in"}
          </button>
          <button
            type="button"
            className="auth-btn auth-btn--secondary auth-verification__send"
            onClick={handleResendLoginCode}
            disabled={verifying || resendCooldown > 0}
          >
            {resendCooldown > 0 ? `Resend code in ${resendCooldown}s` : "Resend code"}
          </button>
          <button
            type="button"
            className="auth-btn auth-btn--secondary auth-verification__send"
            onClick={() => {
              setChallengeId("");
              setVerificationCode("");
              setResendCooldown(0);
              setError("");
            }}
            disabled={verifying}
          >
            Back to sign in
          </button>
        </form>
      )}
    </AuthLayout>
  );
}
